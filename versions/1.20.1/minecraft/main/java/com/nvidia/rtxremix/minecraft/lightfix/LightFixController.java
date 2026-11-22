/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lightfix;

import com.nvidia.rtxremix.RemixBridge;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import com.nvidia.rtxremix.minecraft.terrain.capture.GlassContactFaces;
import java.nio.charset.StandardCharsets;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

/**
 * Holds the state of the light fix and applies it: the mesh and material switches live in
 * {@link LightFixState} and {@link GlassContactFaces}, and the shader side is driven through Remix options
 * written here every time something changes. The settings menu reads and writes this class, so the menu
 * save, reset and reset all apply to it.
 *
 * <p>The patched runtime runs the fixed shader code only while {@code rtx.viewDistance.noiseScale} is above
 * 20.0005 and the shipped code while it is exactly the shipped 20 (see {@link LightFixState#noiseScale}).
 * Everything is written again whenever a setting changes, and checked once a second in case another writer
 * changed it.
 */
public final class LightFixController {
    private static final String NOISE_SCALE = "rtx.viewDistance.noiseScale";
    private static final String TRANSMISSION_APPROX = "rtx.enableTransmissionApproximationInIndirectRays";
    /** Water is a real surface for bounce rays, so a path through a water column needs more bounces than 4. */
    private static final String PATH_MAX_BOUNCES = "rtx.pathMaxBounces";
    /**
     * SHaRC history length. Remix defaults to 10 frames; the NVIDIA Minecraft rtx.conf raises it to 1000, which
     * makes cached light linger for many seconds after a light goes away.
     */
    private static final String SHARC_FRAMES = "rtx.spatiallyHashedRadianceCache.maxNumFramesToAccumulate";
    /** GI Spread and reach: Russian roulette ends paths early, so indirect light grows stronger near a surface. */
    private static final String RUSSIAN_ROULETTE = "rtx.enableRussianRoulette";
    /** GI Spread and reach: how much a bounce ray cone widens after an indirect BRDF sample (default 0.05). */
    private static final String INDIRECT_SPREAD = "rtx.indirectRaySpreadAngleFactor";
    /** NEE cache shadow rays use the indirect shadow mask; alpha-blended instances are in it only when this is on. */
    private static final String INDIRECT_ALPHA_SHADOWS = "rtx.enableIndirectAlphaBlendShadows";
    /**
     * Better translucent scatter (experimental, off by default): the patched integrate_direct and bounce shaders
     * let light pass through subsurface blocks (quartz and similar) only while the Y of this debug option is
     * 65533. X stays 65535, an off-screen pixel, so the SSS sampling marker never draws.
     */
    private static final String SSS_DEBUG_PIXEL = "rtx.subsurface.diffusionProfileDebugPixelPosition";

    private static volatile boolean fixEnabled = true;
    private static volatile boolean hotkeys = true;
    private static volatile int saturationPercent = 100;
    private static volatile int paneDepthPercent = 150;
    private static volatile boolean waterUnderside = false;
    private static volatile boolean waterNudge = true;
    private static volatile boolean glassGap = true;
    private static volatile boolean textureBlendFix = true;
    private static volatile boolean betterScatter = false;
    private static volatile boolean fastLightFade = true;
    /** GI Spread and reach: 0 Off, 1 Low (default), 2 Medium, 3 High. */
    private static volatile int giReach = 1;
    private static volatile int glassDepthPercent = 100;
    private static volatile int waterBluePercent = 100;
    private static volatile int sunSizePercent = 100;

    private static volatile boolean optionApplied;
    private static volatile boolean rebuildPending;
    private static boolean scatterWarned;
    private static String indirectAlphaDefault;
    private static int verifyTicks;
    private static int driftRewrites;
    private static final int MAX_DRIFT_REWRITES = 3;
    private static Runnable saveSettings = () -> { };

    private static KeyMapping toggleKey;
    private static KeyMapping undersideKey;
    private static KeyMapping nudgeKey;

    private LightFixController() {}

    // ---- start-up ----

    /**
     * Pushes every switch to the code that reads it. The setters only push a value when it changes, and saved
     * settings are applied through them, so a saved value equal to the default here would never reach the readers
     * otherwise (Water Off Glass stayed off until toggled off and on). Call once at client initialisation.
     */
    public static void initialize(Runnable save) {
        saveSettings = save == null ? () -> { } : save;
        LightFixState.enabled = fixEnabled;
        LightFixState.textureBlendFix = textureBlendFix;
        LightFixState.skySizeScale = sunSizePercent / 100.0f;
        LightFixState.glassDepthPercent = glassDepthPercent;
        LightFixState.waterBluePercent = waterBluePercent;
        GlassContactFaces.nudgeWater = waterNudge;
        GlassContactFaces.separateGlass = glassGap;
        GlassContactFaces.keepWaterUnderside = waterUnderside;
    }

    /** The assignable hotkeys, in the order the settings menu lists them. Numpad 1 toggles the fix; the others are unbound. */
    public static KeyMapping[] createKeys() {
        toggleKey = new KeyMapping("key.lightfix.toggle", 321, "key.categories.misc");
        undersideKey = new KeyMapping("key.lightfix.waterUnderside", -1, "key.categories.misc");
        nudgeKey = new KeyMapping("key.lightfix.waterNudge", -1, "key.categories.misc");
        return new KeyMapping[] {toggleKey, undersideKey, nudgeKey};
    }

    public static int hotkeyCount() {
        return 3;
    }

    public static KeyMapping getHotkey(int i) {
        return i == 0 ? toggleKey : i == 1 ? undersideKey : nudgeKey;
    }

    // ---- state read and written by the settings menu ----

    public static boolean isFixEnabled() {
        return fixEnabled;
    }

    public static void setFixEnabled(boolean on) {
        if (on == fixEnabled) {
            return;
        }
        fixEnabled = on;
        LightFixState.enabled = on;
        markDirty();
        // The terrain is rebuilt only AFTER the runtime options are written (see onClientTick): instances created
        // while the old options were live could keep the old shadow mask and fix state until captured again.
        rebuildPending = true;
    }

    public static int getSaturation() {
        return saturationPercent;
    }

    public static void setSaturation(int percent) {
        int p = Math.max(25, Math.min(200, percent));
        if (p != saturationPercent) {
            saturationPercent = p;
            markDirty();
        }
    }

    public static int getPaneDepth() {
        return paneDepthPercent;
    }

    public static void setPaneDepth(int percent) {
        int p = Math.max(0, Math.min(280, percent));
        if (p != paneDepthPercent) {
            paneDepthPercent = p;
            markDirty();
        }
    }

    public static boolean isWaterUnderside() {
        return waterUnderside;
    }

    public static void setWaterUnderside(boolean on) {
        if (on == waterUnderside) {
            return;
        }
        waterUnderside = on;
        GlassContactFaces.keepWaterUnderside = on;
        if (fixEnabled) {
            rebuildTerrain();
        }
    }

    public static boolean isWaterNudge() {
        return waterNudge;
    }

    public static void setWaterNudge(boolean on) {
        if (on == waterNudge) {
            return;
        }
        waterNudge = on;
        GlassContactFaces.nudgeWater = on;
        if (fixEnabled) {
            rebuildTerrain();
        }
    }

    public static boolean isGlassGap() {
        return glassGap;
    }

    public static void setGlassGap(boolean on) {
        if (on == glassGap) {
            return;
        }
        glassGap = on;
        GlassContactFaces.separateGlass = on;
        if (fixEnabled) {
            rebuildTerrain();
        }
    }

    /** Glass block depth in percent (100 = shipped); read when block materials are built, so it applies after a reload. */
    public static int getGlassDepth() {
        return glassDepthPercent;
    }

    public static void setGlassDepth(int percent) {
        glassDepthPercent = Math.max(75, Math.min(400, percent));
        LightFixState.glassDepthPercent = glassDepthPercent;
    }

    /** Water blue transmittance in percent (100 = shipped); read when the water material is built (resource reload). */
    public static int getWaterBlue() {
        return waterBluePercent;
    }

    public static void setWaterBlue(int percent) {
        waterBluePercent = Math.max(25, Math.min(150, percent));
        LightFixState.waterBluePercent = waterBluePercent;
    }

    /** Sun and moon apparent size in percent of the shipped size; bigger = softer shadow edges. */
    public static int getSunSize() {
        return sunSizePercent;
    }

    public static void setSunSize(int percent) {
        sunSizePercent = Math.max(100, Math.min(2000, percent));
        LightFixState.skySizeScale = sunSizePercent / 100.0f;
    }

    /**
     * GI Spread and reach (with the master switch on): 0 Off = Remix own values (Russian roulette on, spread 0.05);
     * 1 Low = Russian roulette off, spread 0.05; 2 Medium = off, 0.025; 3 High = off, 0.0.
     */
    public static int getGiReach() {
        return giReach;
    }

    public static void setGiReach(int level) {
        int l = Math.max(0, Math.min(3, level));
        if (l != giReach) {
            giReach = l;
            markDirty();
        }
    }

    public static boolean isFastLightFade() {
        return fastLightFade;
    }

    public static void setFastLightFade(boolean on) {
        if (on != fastLightFade) {
            fastLightFade = on;
            markDirty();
        }
    }

    public static boolean isBetterScatter() {
        return betterScatter;
    }

    public static void setBetterScatter(boolean on) {
        if (on != betterScatter) {
            betterScatter = on;
            markDirty();
        }
    }

    public static boolean isHotkeys() {
        return hotkeys;
    }

    public static void setHotkeys(boolean on) {
        hotkeys = on;
    }

    /**
     * Texture blend/horizon fix (with the master switch on): the patched runtime caps the mip chain of the block
     * atlases. The mark is set when a texture is created, so a change reloads the resources.
     */
    public static boolean isTextureBlendFix() {
        return textureBlendFix;
    }

    public static void setTextureBlendFix(boolean on) {
        if (on == textureBlendFix) {
            return;
        }
        textureBlendFix = on;
        LightFixState.textureBlendFix = on;
        try {
            // only in a world (not while the game is loading or saved settings are being applied); otherwise the
            // next resource load (start, F3+T) picks it up
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.level != null) {
                mc.reloadResourcePacks();
            }
        } catch (Throwable t) {
            MinecraftRuntime.LOGGER.warn("Light fix: resource reload for the texture blend fix failed", t);
        }
    }

    // ---- hotkeys and applying the options to the runtime ----

    /** Called at the end of every client tick: hotkeys, then (re)writing the runtime options until they are accepted. */
    public static void onClientTick(Minecraft client) {
        while (toggleKey != null && toggleKey.consumeClick()) {
            if (hotkeys) {
                setFixEnabled(!fixEnabled);
                announce(client, "Light Fix: " + (fixEnabled ? "ON" : "OFF"));
                saveSettings.run();
            }
        }
        while (undersideKey != null && undersideKey.consumeClick()) {
            if (hotkeys) {
                setWaterUnderside(!waterUnderside);
                announce(client, "Water Surface Underside: " + (waterUnderside ? "ON" : "OFF"));
                saveSettings.run();
            }
        }
        while (nudgeKey != null && nudgeKey.consumeClick()) {
            if (hotkeys) {
                setWaterNudge(!waterNudge);
                announce(client, "Water Off Glass: " + (waterNudge ? "ON" : "OFF"));
                saveSettings.run();
            }
        }
        verifyOptions();
        // The Remix bridge is not up at client init, so keep trying each tick until the writes are accepted.
        if (!optionApplied) {
            optionApplied = writeOptions();
            if (optionApplied && rebuildPending) {
                rebuildPending = false;
                rebuildTerrain();
            }
            if (optionApplied) {
                MinecraftRuntime.LOGGER.info("Light fix {}", fixEnabled ? "ON" : "OFF");
            }
        }
    }

    private static void announce(Minecraft client, String text) {
        if (client.player != null) {
            client.player.displayClientMessage(Component.literal(text), true);
        }
    }

    /** A setting changed: write the options again and start a fresh drift budget. */
    private static void markDirty() {
        driftRewrites = 0;
        optionApplied = false;
    }

    private static void rebuildTerrain() {
        try {
            MinecraftRuntime.rebuildLoadedTerrain();
        } catch (Throwable t) {
            // no world or renderer yet (settings are applied at start): the terrain is built with the new value
        }
    }

    private static String desiredNoise() {
        return LightFixState.noiseScale(fixEnabled, saturationPercent, paneDepthPercent);
    }

    /** Current resolved value of a Remix option as text, or null when it cannot be read. */
    private static String readResolved(String key) {
        try {
            byte[] out = new byte[256];
            // returns the size of the value including its NUL byte, or a negative Remix error code
            int size = RemixBridge.getConfigVariableResolved(key, out);
            if (size <= 1 || size > out.length) {
                return null;
            }
            String value = new String(out, 0, size - 1, StandardCharsets.UTF_8).trim();
            return value.isEmpty() ? null : value;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Float readFloat(String key) {
        String text = readResolved(key);
        try {
            return text == null ? null : Float.parseFloat(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Every second: the runtime must still hold the value this class wrote (another writer, a settings save or a
     * config reload could change it, and the patched shaders read the fix state from it). A mismatch is logged and
     * everything is written again, at most a few times in a row: a value that keeps coming back changed is held
     * by something that outranks runtime writes (a user.conf entry), and rewriting it every second would not help.
     *
     * <p>The runtime reports a float with six significant digits (20.0132 for the 20.01324081 written), so the
     * comparison tolerates that rounding. The smallest difference that matters, between off (20) and any on
     * value, is about 0.004.
     */
    private static void verifyOptions() {
        if (!optionApplied || driftRewrites >= MAX_DRIFT_REWRITES || ++verifyTicks < 20) {
            return;
        }
        verifyTicks = 0;
        Float noise = readFloat(NOISE_SCALE);
        if (noise == null) {
            return;
        }
        float wanted = Float.parseFloat(desiredNoise());
        if (Math.abs(noise - wanted) < 0.0001f) {
            driftRewrites = 0;
            return;
        }
        if (++driftRewrites >= MAX_DRIFT_REWRITES) {
            MinecraftRuntime.LOGGER.warn("Light fix: noiseScale keeps reading {} instead of {}; something that outranks "
                    + "runtime writes holds it (a rtx.viewDistance.noiseScale entry in user.conf?). Not rewriting it again.",
                    noise, wanted);
            return;
        }
        MinecraftRuntime.LOGGER.info("Light fix: runtime option drifted (noiseScale={} wanted {}); writing it again",
                noise, wanted);
        optionApplied = false;
    }

    private static boolean writeOptions() {
        try {
            boolean on = fixEnabled;
            int a = RemixBridge.setConfigVariable(NOISE_SCALE, desiredNoise());
            // the shipped value in both states: with it False the bounce-ray resolve applies no glass colour at all
            int b = RemixBridge.setConfigVariable(TRANSMISSION_APPROX, "True");
            if (indirectAlphaDefault == null) {
                String current = readResolved(INDIRECT_ALPHA_SHADOWS);
                indirectAlphaDefault = current != null ? current : "True";
            }
            int c = RemixBridge.setConfigVariable(INDIRECT_ALPHA_SHADOWS, on ? "True" : indirectAlphaDefault);
            // GI Spread and reach: Remix own defaults whenever the setting or the master switch is off
            int level = on ? giReach : 0;
            int d = RemixBridge.setConfigVariable(RUSSIAN_ROULETTE, level == 0 ? "True" : "False");
            int e = RemixBridge.setConfigVariable(INDIRECT_SPREAD, level == 3 ? "0.0" : level == 2 ? "0.025" : "0.05");
            // 8 bounces while the fix is on (water and glass refraction chains), the Remix default of 4 when off
            int f = RemixBridge.setConfigVariable(PATH_MAX_BOUNCES, on ? "8" : "4");
            // SHaRC history: 10 frames while the fix and Fast light fade are on, the NVIDIA 1000 otherwise
            int g = RemixBridge.setConfigVariable(SHARC_FRAMES, on && fastLightFade ? "10" : "1000");
            // Better translucent scatter: Y 65533 = on, anything else = off
            int h = RemixBridge.setConfigVariable(SSS_DEBUG_PIXEL, on && betterScatter ? "65535, 65533" : "65535, 65535");
            if (h != 0 && !scatterWarned) {
                // not part of the result: a runtime without this option must not make every option be rewritten each tick
                scatterWarned = true;
                MinecraftRuntime.LOGGER.warn("Light fix: better translucent scatter switch not accepted by the runtime ({})", h);
            }
            boolean ok = a == 0 && b == 0 && c == 0 && d == 0 && e == 0 && f == 0 && g == 0;
            if (ok) {
                MinecraftRuntime.LOGGER.info("Light fix: options written, noiseScale {} (runtime now {})",
                        desiredNoise(), readFloat(NOISE_SCALE));
            }
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }
}
