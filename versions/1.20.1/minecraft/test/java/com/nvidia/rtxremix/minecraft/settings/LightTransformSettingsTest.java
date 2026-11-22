/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class LightTransformSettingsTest {

    private static List<RtxSetting<?>> contributed() {
        List<RtxSetting<?>> list = new ArrayList<>();
        LightTransformSettings.contribute(list);
        return list;
    }

    @AfterEach
    void restoreDefaults() {
        contributed().forEach(RtxSetting::reset);
    }

    @Test
    void contributesFourteenUniqueSettingsToTheLightTransformGroup() {
        List<RtxSetting<?>> list = contributed();
        assertEquals(14, list.size());
        Set<String> ids = new HashSet<>();
        for (RtxSetting<?> setting : list) {
            assertEquals(SettingGroup.LIGHT_TRANSFORM, setting.group(), setting.id());
            assertTrue(ids.add(setting.id()), "duplicate id " + setting.id());
            assertTrue(setting.id().startsWith("light."), setting.id());
        }
    }

    @Test
    void everyDefaultIsInRangeAndIsWhatTheControllerStartsWith() {
        for (RtxSetting<?> setting : contributed()) {
            assertTrue(setting.kind() == RtxSetting.Kind.BOOL
                    || setting.inRange(((Number) setting.defaultValue()).doubleValue()), setting.id());
            assertEquals(setting.defaultValue(), setting.get(), setting.id() + " starts away from its default");
            assertTrue(setting.isDefault(), setting.id());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void everySettingAppliesAndReadsBackItsValue() {
        for (RtxSetting<?> setting : contributed()) {
            if (setting.kind() == RtxSetting.Kind.BOOL) {
                RtxSetting<Boolean> bool = (RtxSetting<Boolean>) setting;
                boolean flipped = !bool.get();
                bool.apply(flipped);
                assertEquals(flipped, bool.get(), setting.id());
            } else {
                RtxSetting<Integer> number = (RtxSetting<Integer>) setting;
                int target = (int) number.max();
                number.apply(target);
                assertEquals(target, number.get(), setting.id());
            }
            setting.reset();
            assertTrue(setting.isDefault(), setting.id() + " did not reset");
        }
    }

    @Test
    void everyLabelAndTooltipExistsInTheLanguageFile() {
        JsonObject lang;
        try (InputStream in = getClass().getResourceAsStream("/assets/rtx-remix-renderer/lang/en_us.json")) {
            assertNotNull(in);
            lang = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        for (RtxSetting<?> setting : contributed()) {
            assertTrue(lang.has(setting.labelKey()), "missing " + setting.labelKey());
            assertTrue(lang.has(setting.tooltipKey()), "missing " + setting.tooltipKey());
        }
        for (int level = 0; level <= 3; level++) {
            assertTrue(lang.has("rtxremix.lightfix.giReach." + level), "missing GI reach level " + level);
        }
        for (int i = 0; i < 3; i++) {
            assertTrue(lang.has("rtxremix.hotkey." + i), "missing hotkey name " + i);
        }
        assertTrue(lang.has("rtxremix.settings.category.lightTransform"));
        assertTrue(lang.has("rtxremix.settings.group.lightTransform"));
    }
}
