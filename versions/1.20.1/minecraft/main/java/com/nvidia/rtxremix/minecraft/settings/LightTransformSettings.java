/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import com.nvidia.rtxremix.minecraft.lightfix.LightFixController;
import java.util.List;

/**
 * Adds the "Light Transform Modifications" settings to the RTX settings menu. They are backed by
 * {@link LightFixController}, which holds the state, so the menu save, the per-page Reset and Reset all apply.
 */
final class LightTransformSettings {
    private LightTransformSettings() {}

    private static String label(String id) {
        return "rtxremix.lightfix." + id;
    }

    private static RtxSetting<Boolean> bool(String id, boolean def, java.util.function.Supplier<Boolean> get,
                                            java.util.function.Consumer<Boolean> set) {
        return RtxSetting.ofBool("light." + id, SettingGroup.LIGHT_TRANSFORM, label(id), label(id) + ".tip", def, get, set);
    }

    private static RtxSetting<Integer> percent(String id, int min, int max, int def, int step,
                                               java.util.function.Supplier<Integer> get,
                                               java.util.function.Consumer<Integer> set) {
        return RtxSetting.ofInt("light." + id, SettingGroup.LIGHT_TRANSFORM, label(id), label(id) + ".tip",
                min, max, def, get, set).withStep(step);
    }

    /** Called at the end of RtxSettingsFactory.build with the list that becomes the registry. */
    static void contribute(List<RtxSetting<?>> list) {
        list.add(bool("fix", true, LightFixController::isFixEnabled, LightFixController::setFixEnabled));
        // GI Spread and reach is a 4-step button (Off, Low, Medium, High), not a percentage
        list.add(RtxSetting.ofInt("light.giReach", SettingGroup.LIGHT_TRANSFORM, label("giReach"), label("giReach") + ".tip",
                0, 3, 1, LightFixController::getGiReach, LightFixController::setGiReach));
        list.add(percent("saturation", 25, 200, 100, 5, LightFixController::getSaturation, LightFixController::setSaturation));
        list.add(percent("paneDepth", 0, 280, 150, 10, LightFixController::getPaneDepth, LightFixController::setPaneDepth));
        list.add(percent("glassDepth", 75, 400, 100, 25, LightFixController::getGlassDepth, LightFixController::setGlassDepth));
        list.add(percent("waterBlue", 25, 150, 100, 5, LightFixController::getWaterBlue, LightFixController::setWaterBlue));
        list.add(bool("textureBlendFix", true, LightFixController::isTextureBlendFix, LightFixController::setTextureBlendFix));
        list.add(bool("betterScatter", false, LightFixController::isBetterScatter, LightFixController::setBetterScatter));
        list.add(bool("fastLightFade", true, LightFixController::isFastLightFade, LightFixController::setFastLightFade));
        list.add(bool("glassGap", true, LightFixController::isGlassGap, LightFixController::setGlassGap));
        list.add(bool("waterUnderside", false, LightFixController::isWaterUnderside, LightFixController::setWaterUnderside));
        list.add(bool("waterNudge", true, LightFixController::isWaterNudge, LightFixController::setWaterNudge));
        list.add(percent("sunSize", 100, 2000, 100, 50, LightFixController::getSunSize, LightFixController::setSunSize));
        list.add(bool("hotkeys", true, LightFixController::isHotkeys, LightFixController::setHotkeys));
    }
}
