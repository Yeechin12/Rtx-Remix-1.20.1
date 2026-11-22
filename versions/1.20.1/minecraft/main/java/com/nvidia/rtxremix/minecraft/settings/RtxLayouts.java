/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import net.minecraft.client.gui.layouts.LayoutSettings;

/**
 * Builders for the layouts the settings screens use: rows and columns that size themselves to their children
 * (see {@link FlowLayout}), with a fixed gap between them.
 */
final class RtxLayouts {
    private RtxLayouts() {
    }

    static FlowLayout horizontal(int spacing) {
        return FlowLayout.horizontal(spacing);
    }

    static FlowLayout vertical(int spacing) {
        return FlowLayout.vertical(spacing);
    }

    /** Settings for one child of {@code layout}, centred across the layout. */
    static LayoutSettings centered(FlowLayout layout) {
        return layout.newChildLayoutSettings().alignHorizontallyCenter();
    }

    /** Settings for one child of {@code layout}, with extra space above it. */
    static LayoutSettings withTopPadding(FlowLayout layout, int top) {
        return layout.newChildLayoutSettings().paddingTop(top);
    }
}
