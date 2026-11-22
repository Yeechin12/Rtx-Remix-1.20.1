/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.layouts.AbstractLayout;
import net.minecraft.client.gui.layouts.Layout;
import net.minecraft.client.gui.layouts.LayoutElement;
import net.minecraft.client.gui.layouts.LayoutSettings;

/**
 * A row or column that sizes itself to its children, with a fixed gap between them. Minecraft 1.20.1 has no such
 * layout: its {@code LinearLayout} has a fixed size and spreads whatever space is left between the children, so
 * one created at size 0 squeezes them on top of each other. Later versions size it to the content, which the
 * settings screens rely on. Per-child padding and alignment come from {@link LayoutSettings}.
 */
final class FlowLayout extends AbstractLayout {
    private record Child(LayoutElement element, LayoutSettings.LayoutSettingsImpl settings) {}

    private final boolean vertical;
    private final int spacing;
    private final List<Child> children = new ArrayList<>();

    private FlowLayout(boolean vertical, int spacing) {
        super(0, 0, 0, 0);
        this.vertical = vertical;
        this.spacing = spacing;
    }

    static FlowLayout vertical(int spacing) {
        return new FlowLayout(true, spacing);
    }

    static FlowLayout horizontal(int spacing) {
        return new FlowLayout(false, spacing);
    }

    /** Settings for one child: no padding, aligned to the start of the cross axis. */
    LayoutSettings newChildLayoutSettings() {
        return LayoutSettings.defaults();
    }

    <T extends LayoutElement> T addChild(T element) {
        return addChild(element, newChildLayoutSettings());
    }

    <T extends LayoutElement> T addChild(T element, LayoutSettings settings) {
        children.add(new Child(element, settings.getExposed()));
        return element;
    }

    @Override
    public void visitChildren(Consumer<LayoutElement> consumer) {
        for (Child child : children) {
            consumer.accept(child.element());
        }
    }

    @Override
    public void arrangeElements() {
        for (Child child : children) {
            if (child.element() instanceof Layout nested) {
                nested.arrangeElements();
            }
        }
        int primary = 0;
        int secondary = 0;
        for (int i = 0; i < children.size(); i++) {
            Child child = children.get(i);
            primary += (i > 0 ? spacing : 0) + extent(child, vertical);
            secondary = Math.max(secondary, extent(child, !vertical));
        }
        this.width = vertical ? secondary : primary;
        this.height = vertical ? primary : secondary;

        int cursor = vertical ? getY() : getX();
        for (Child child : children) {
            LayoutSettings.LayoutSettingsImpl s = child.settings();
            LayoutElement e = child.element();
            if (vertical) {
                e.setY(cursor + s.paddingTop);
                int slack = secondary - extent(child, false);
                e.setX(getX() + s.paddingLeft + Math.round(slack * s.xAlignment));
                cursor += extent(child, true) + spacing;
            } else {
                e.setX(cursor + s.paddingLeft);
                int slack = secondary - extent(child, true);
                e.setY(getY() + s.paddingTop + Math.round(slack * s.yAlignment));
                cursor += extent(child, false) + spacing;
            }
        }
    }

    /** The child size along the vertical axis (or the horizontal one) including its padding. */
    private static int extent(Child child, boolean alongVertical) {
        LayoutSettings.LayoutSettingsImpl s = child.settings();
        return alongVertical
                ? s.paddingTop + child.element().getHeight() + s.paddingBottom
                : s.paddingLeft + child.element().getWidth() + s.paddingRight;
    }
}
