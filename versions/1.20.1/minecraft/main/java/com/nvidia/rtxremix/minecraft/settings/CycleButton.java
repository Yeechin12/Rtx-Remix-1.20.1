/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/**
 * A button that steps an integer setting through min..max on each click and wraps around (used for GI Spread and
 * reach: Off, Low, Medium, High). Its text is the language entry label key + "." + value.
 */
final class CycleButton extends Button {
    private final RtxSetting<Integer> setting;
    private final int min;
    private final int max;

    CycleButton(RtxSetting<Integer> setting, int width, int min, int max) {
        super(0, 0, width, 20, Component.empty(), button -> { }, DEFAULT_NARRATION);
        this.setting = setting;
        this.min = min;
        this.max = max;
        setTooltip(Tooltip.create(Component.translatable(setting.tooltipKey())));
        refresh();
    }

    private void refresh() {
        setMessage(Component.translatable(setting.labelKey() + "." + setting.get()));
    }

    @Override
    public void onPress() {
        int value = setting.get();
        setting.apply(value >= max ? min : value + 1);
        refresh();
    }
}
