/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import org.jetbrains.annotations.Nullable;

/**
 * Scrolling two-column settings list. Minecraft 1.20.1's own {@code OptionsList} can only hold
 * {@link OptionInstance} rows; the RTX screens also need plain widget rows (a label beside a button),
 * so this list holds both.
 */
final class RtxOptionsList extends ContainerObjectSelectionList<RtxOptionsList.Row> {
    private static final int FULL_WIDTH = 310;
    private static final int HALF_WIDTH = 150;
    private static final int GAP = 10;

    RtxOptionsList(Minecraft minecraft, int width, int height, int top, int bottom, int itemHeight) {
        super(minecraft, width, height, top, bottom, itemHeight);
        this.centerListVertically = false;
    }

    /** A full-width option. */
    void addBig(OptionInstance<?> option) {
        addEntry(new Row(List.of(
                option.createButton(minecraft.options, this.width / 2 - FULL_WIDTH / 2, 0, FULL_WIDTH))));
    }

    /** Two options side by side; {@code second} may be null. */
    void addSmall(OptionInstance<?> first, @Nullable OptionInstance<?> second) {
        int left = this.width / 2 - HALF_WIDTH - GAP / 2;
        AbstractWidget a = first.createButton(minecraft.options, left, 0, HALF_WIDTH);
        if (second == null) {
            addEntry(new Row(List.of(a)));
        } else {
            addEntry(new Row(List.of(a, second.createButton(minecraft.options, left + HALF_WIDTH + GAP, 0, HALF_WIDTH))));
        }
    }

    void addSmall(OptionInstance<?>[] options) {
        for (int i = 0; i < options.length; i += 2) {
            addSmall(options[i], i < options.length - 1 ? options[i + 1] : null);
        }
    }

    /** A row of ready-made widgets: the second may be null (the first is then alone on the row). */
    void addSmall(AbstractWidget first, @Nullable AbstractWidget second) {
        int left = this.width / 2 - HALF_WIDTH - GAP / 2;
        first.setX(left);
        if (second == null) {
            addEntry(new Row(List.of(first)));
        } else {
            second.setX(left + HALF_WIDTH + GAP);
            addEntry(new Row(List.of(first, second)));
        }
    }

    /**
     * A row of a name and its control that share the full row width: the name takes {@code nameWidth}, the
     * control the rest after the gap. Both widgets must already have those widths.
     */
    void addRow(AbstractWidget name, AbstractWidget control, int nameWidth) {
        int left = this.width / 2 - FULL_WIDTH / 2;
        name.setX(left);
        control.setX(left + nameWidth + GAP);
        addEntry(new Row(List.of(name, control)));
    }

    /** Applies slider changes held until release (see {@link DeferredSettings}). */
    void applyUnsavedChanges() {
        DeferredSettings.flush();
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        boolean handled = super.mouseReleased(mouseX, mouseY, button);
        DeferredSettings.flush();
        return handled;
    }

    @Override
    public int getRowWidth() {
        return 400;
    }

    @Override
    protected int getScrollbarPosition() {
        return super.getScrollbarPosition() + 32;
    }

    static final class Row extends ContainerObjectSelectionList.Entry<Row> {
        private final List<AbstractWidget> children;

        Row(List<AbstractWidget> children) {
            this.children = children;
        }

        @Override
        public void render(GuiGraphics graphics, int index, int top, int left, int width, int height,
                           int mouseX, int mouseY, boolean hovered, float partialTick) {
            for (AbstractWidget widget : children) {
                widget.setY(top);
                widget.render(graphics, mouseX, mouseY, partialTick);
            }
        }

        @Override
        public List<? extends GuiEventListener> children() {
            return children;
        }

        @Override
        public List<? extends NarratableEntry> narratables() {
            return children;
        }
    }
}
