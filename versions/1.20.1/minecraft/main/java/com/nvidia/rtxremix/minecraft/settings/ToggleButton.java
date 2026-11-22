/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** An On/Off button for a boolean setting, shown beside the name of the setting. */
final class ToggleButton extends Button {
    private final RtxSetting<Boolean> setting;

    ToggleButton(RtxSetting<Boolean> setting, int width) {
        super(0, 0, width, 20, Component.empty(), button -> { }, DEFAULT_NARRATION);
        this.setting = setting;
        setTooltip(Tooltip.create(Component.translatable(setting.tooltipKey())));
        refresh();
    }

    private void refresh() {
        setMessage(setting.get() ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF);
    }

    @Override
    public void onPress() {
        setting.apply(!setting.get());
        refresh();
    }
}
