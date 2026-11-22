/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

/**
 * A percent slider shown beside its name. Whole steps between min and max: the handle snaps to the step, the
 * left and right keys move one step, and the value is applied while dragging so the change shows live.
 */
final class PercentSlider extends AbstractSliderButton {
    private final RtxSetting<Integer> setting;
    private final int min;
    private final int max;
    private final int step;

    PercentSlider(RtxSetting<Integer> setting, int width, int min, int max, int step) {
        super(0, 0, width, 20, Component.empty(), position(setting.get(), min, max));
        this.setting = setting;
        this.min = min;
        this.max = max;
        this.step = step;
        setTooltip(Tooltip.create(Component.translatable(setting.tooltipKey())));
        updateMessage();
    }

    static int percent(double position, int min, int max, int step) {
        int steps = (int) Math.round(position * (max - min) / (double) step);
        return Math.max(min, Math.min(max, min + steps * step));
    }

    static double position(int percent, int min, int max) {
        int p = Math.max(min, Math.min(max, percent));
        return (p - min) / (double) (max - min);
    }

    @Override
    protected void updateMessage() {
        setMessage(Component.literal(percent(value, min, max, step) + "%"));
    }

    @Override
    protected void applyValue() {
        int p = percent(value, min, max, step);
        value = position(p, min, max);
        setting.apply(p);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == 263 || keyCode == 262) {
            int p = Math.max(min, Math.min(max, percent(value, min, max, step) + (keyCode == 263 ? -step : step)));
            value = position(p, min, max);
            applyValue();
            updateMessage();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
}
