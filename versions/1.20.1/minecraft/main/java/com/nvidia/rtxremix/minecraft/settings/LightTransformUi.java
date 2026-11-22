/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import com.nvidia.rtxremix.minecraft.lightfix.LightFixController;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/**
 * Lays out the "Light Transform Modifications" page: every setting is a row with its name on the left (long names
 * do not fit a 150 px button) and its control on the right, then the hotkey rows. The page body asks this class
 * to fill it in place of the generic option layout.
 */
final class LightTransformUi {
    /** Name column and control column of a setting row (310 px in all with the 10 px gap). */
    static final int NAME_WIDTH = 215;
    static final int CONTROL_WIDTH = 85;

    private LightTransformUi() {}

    @SuppressWarnings("unchecked")
    static void addGroup(RtxOptionsList list, Font font, SettingGroup group, List<RtxSetting<?>> settings) {
        list.addSmall(new StringWidget(310, 20,
                Component.translatable(group.labelKey()).withStyle(ChatFormatting.BOLD), font), null);
        for (RtxSetting<?> setting : settings) {
            StringWidget name = new StringWidget(NAME_WIDTH, 20, Component.translatable(setting.labelKey()), font);
            name.alignLeft();
            name.setTooltip(Tooltip.create(Component.translatable(setting.tooltipKey())));
            if (setting.kind() == RtxSetting.Kind.BOOL) {
                list.addRow(name, new ToggleButton((RtxSetting<Boolean>) setting, CONTROL_WIDTH), NAME_WIDTH);
            } else if ("light.giReach".equals(setting.id())) {
                list.addRow(name, new CycleButton((RtxSetting<Integer>) setting, CONTROL_WIDTH, (int) setting.min(), (int) setting.max()), NAME_WIDTH);
            } else {
                list.addRow(name, new PercentSlider((RtxSetting<Integer>) setting, CONTROL_WIDTH,
                        (int) setting.min(), (int) setting.max(), setting.step()), NAME_WIDTH);
            }
        }
        addHotkeys(list, font);
    }

    private static void addHotkeys(RtxOptionsList list, Font font) {
        int count = LightFixController.hotkeyCount();
        list.addSmall(new StringWidget(310, 20,
                Component.translatable("rtxremix.hotkey.header").withStyle(ChatFormatting.BOLD), font), null);
        for (int i = 0; i < count; i++) {
            KeyMapping binding = LightFixController.getHotkey(i);
            if (binding == null) {
                continue;
            }
            KeyBindButton key = new KeyBindButton(binding, 150, Component.translatable("rtxremix.hotkey." + i));
            Button unbind = Button.builder(Component.translatable("rtxremix.hotkey.unbind"), b -> key.unbind())
                    .size(150, 20).build();
            list.addSmall(key, unbind);
        }
    }
}
