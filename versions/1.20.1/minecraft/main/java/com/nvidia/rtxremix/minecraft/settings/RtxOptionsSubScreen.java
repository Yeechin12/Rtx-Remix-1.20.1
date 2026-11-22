/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.layouts.FrameLayout;
import net.minecraft.client.gui.screens.OptionsSubScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Base of the RTX settings screens. Minecraft 1.20.1's {@link OptionsSubScreen} only keeps the parent
 * screen and the options; later versions also build the scrolling list, header and footer. This class
 * supplies that shape ({@code list}, {@link #addOptions()}, {@link #addFooter()}) so the screens read the
 * same on every supported version.
 */
abstract class RtxOptionsSubScreen extends OptionsSubScreen {
    private static final int HEADER_HEIGHT = 32;
    private static final int FOOTER_HEIGHT = 32;

    protected RtxOptionsList list;

    protected RtxOptionsSubScreen(Screen parent, Options options, Component title) {
        super(parent, options, title);
    }

    /** Adds the rows to {@link #list}. */
    protected abstract void addOptions();

    /** Builds the footer buttons and hands them to {@link #addToFooter(FlowLayout)}. */
    protected abstract void addFooter();

    /** Places a footer row at the bottom of the screen and registers its widgets. */
    protected final void addToFooter(FlowLayout footer) {
        footer.arrangeElements();
        FrameLayout.centerInRectangle(footer, 0, this.height - FOOTER_HEIGHT, this.width, FOOTER_HEIGHT);
        footer.visitWidgets(this::addRenderableWidget);
    }

    @Override
    protected void init() {
        this.list = new RtxOptionsList(
                this.minecraft, this.width, this.height, HEADER_HEIGHT, this.height - FOOTER_HEIGHT, 25);
        addOptions();
        this.addWidget(this.list);
        addFooter();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics);
        this.list.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);
        super.render(graphics, mouseX, mouseY, partialTick);
    }
}
