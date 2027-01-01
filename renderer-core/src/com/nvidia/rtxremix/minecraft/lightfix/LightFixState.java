/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lightfix;

import com.nvidia.rtxremix.TexturePurpose;
import java.util.Locale;

/**
 * State and pure helpers of the light fix (water and glass colouring the light that passes through them),
 * shared by every Minecraft version. It holds no Minecraft types: the version layers set the switches
 * and the shared renderer code asks it for the values it builds materials and textures from.
 *
 * <p>Everything here is inert until {@link #enabled} is set, so a version layer that does not use the light fix
 * renders exactly as before. The shader side of the fix lives in the patched runtime and reads one
 * Remix option, {@code rtx.viewDistance.noiseScale}, as a live channel; {@link #noiseScale} builds it.
 */
public final class LightFixState {
    /** Master switch. With it off every method below returns its input unchanged. */
    public static volatile boolean enabled = false;

    /**
     * Texture blend/horizon fix: the runtime builds a full mip chain over each whole block atlas, so coarse levels
     * (wide GI ray cones, distant terrain) blend unrelated sprites. The patched runtime caps the chain at 5 levels
     * for textures whose hash carries {@link #MIP_MARK} in its low 16 bits; {@link #texHash} sets that mark.
     * Read when a texture is created, so a change applies after a resource reload.
     */
    public static volatile boolean textureBlendFix = true;

    /** Sun and moon apparent size as a multiple of the shipped 0.53 and 0.52 degrees (1.0 = shipped). */
    public static volatile float skySizeScale = 1.0f;

    /** Glass block depth in percent (100 = shipped). Read when the block materials are built (resource load). */
    public static volatile int glassDepthPercent = 100;

    /** Water blue transmittance scale in percent (100 = shipped 0.89). Read when the water materials are built. */
    public static volatile int waterBluePercent = 100;

    /** Low 16 bits of a marked texture hash; must match MARK in runtime-patch/x86_mipcap.py. */
    public static final long MIP_MARK = 0xB13DL;

    /** The shipped glass transmittance measurement distance, in metres. */
    public static final float SHIPPED_GLASS_MEASURE = 0.35f;

    private LightFixState() {}

    /**
     * The hash handed to the runtime when a texture is created. With the fix off (master switch or
     * {@link #textureBlendFix}) the hash is returned unchanged: an unpatched runtime does not recognise
     * {@link #MIP_MARK}, so there is nothing to defend against and the inert promise holds exactly.
     * While the fix is on, large atlas-sized textures (2048 px or more, not height maps) get the mark in
     * the low 16 bits; the displaced low bits are xor-folded into bits 16..31 first, so two atlases that
     * differ only in their low 16 bits still get different hashes. Every other hash is kept, except that
     * a random hash that happens to carry the mark is changed by one bit, so only marked textures are
     * ever capped. The mod refers to the texture by the handle the runtime returns, not by this value.
     */
    public static long texHash(long hash, int width, int height, int purpose) {
        if (!enabled || !textureBlendFix) {
            return hash;
        }
        boolean mark = Math.max(width, height) >= 2048
                && purpose != TexturePurpose.HEIGHTMAP;
        if (mark) {
            long folded = hash ^ ((hash & 0xFFFFL) << 16);
            return (folded & ~0xFFFFL) | MIP_MARK;
        }
        return (hash & 0xFFFFL) == MIP_MARK ? hash ^ 1L : hash;
    }

    /** Blue transmittance of water (shipped 0.89): b^(100/percent), so below 100 removes blue and above adds it. */
    public static float waterBlue(float shipped) {
        if (!enabled || waterBluePercent == 100) {
            return shipped;
        }
        return (float) Math.pow(shipped, 100.0 / Math.max(10, waterBluePercent));
    }

    /**
     * The glass transmittance measurement distance (shipped 0.35 m). A smaller distance makes a thick glass block
     * absorb more. It stays under 0.5 so the patched shaders still recognise the material as glass.
     */
    public static float glassMeasure(float shipped) {
        if (!enabled || glassDepthPercent == 100) {
            return shipped;
        }
        return Math.min(0.49f, shipped * 100.0f / Math.max(25, glassDepthPercent));
    }

    /** The angular diameter of the sun (0.53 degrees) or moon (0.52), scaled; any other value is returned as is. */
    public static float skyDiameter(float degrees) {
        if (enabled && (degrees == 0.53f || degrees == 0.52f)) {
            return degrees * skySizeScale;
        }
        return degrees;
    }

    /**
     * The one value the patched shaders read the fix state from, {@code rtx.viewDistance.noiseScale} (shipped 20,
     * read by nothing else): off is exactly the shipped 20; on is {@code 20 + m / 2^19} with
     * {@code m = 512 + 64 * saturation% + p}, {@code p = paneDepth% / 5} (0..63, pane depth K = p * 0.05). Every such
     * value is an exact float, and anything above 20.0005 means on.
     */
    public static String noiseScale(boolean fixEnabled, int saturationPercent, int paneDepthPercent) {
        if (!fixEnabled) {
            return "20";
        }
        int p = Math.max(0, Math.min(63, Math.round(paneDepthPercent / 5.0f)));
        int sat = Math.max(0, Math.min(255, saturationPercent));
        int m = 512 + 64 * sat + p;
        return String.format(Locale.ROOT, "%.8f", 20.0 + m / 524288.0);
    }
}
