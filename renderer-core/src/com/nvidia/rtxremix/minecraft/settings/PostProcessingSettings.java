/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import java.util.function.BiConsumer;

/**
 * Tracks post-processing values exposed by the host's settings screen. The
 * authored defaults live in {@code rtx.conf}, so construction is write-free.
 * Live edits, persisted overrides, and Reset appliers call the writer.
 *
 * <p>The writer runs before the local field changes, so a writer failure leaves
 * the getter and the runtime agreeing on the old value instead of forking.
 * Non-finite values are rejected: writing "NaN"/"Infinity" into the config
 * would poison the runtime value.
 */
public final class PostProcessingSettings {

    private static final String EXPOSURE_KEY = "rtx.localtonemap.exposure";
    private static final String SHADOWS_KEY = "rtx.localtonemap.shadows";
    private static final String HIGHLIGHTS_KEY = "rtx.localtonemap.highlights";
    private static final String LOW_LIGHT_ADAPTATION_KEY = "rtx.autoExposure.evMinValue";
    private static final String HIGH_LIGHT_ADAPTATION_KEY = "rtx.autoExposure.evMaxValue";

    private static final float DEFAULT_EXPOSURE = 0.21405728f;
    private static final float DEFAULT_SHADOWS = 1.4f;
    private static final float DEFAULT_HIGHLIGHTS = 2.5f;
    private static final float DEFAULT_LOW_LIGHT_ADAPTATION = -2.5f;
    private static final float DEFAULT_HIGH_LIGHT_ADAPTATION = 1.5f;

    private final BiConsumer<String, String> configWriter;

    private float exposure = DEFAULT_EXPOSURE;
    private float shadowLevel = DEFAULT_SHADOWS;
    private float highlightsLevel = DEFAULT_HIGHLIGHTS;
    private float lowLightAdaptation = DEFAULT_LOW_LIGHT_ADAPTATION;
    private float highLightAdaptation = DEFAULT_HIGH_LIGHT_ADAPTATION;

    public PostProcessingSettings(BiConsumer<String, String> configWriter) {
        if (configWriter == null) throw new NullPointerException("configWriter");
        this.configWriter = configWriter;
    }

    public synchronized float getExposure() {
        return exposure;
    }

    public synchronized void setExposure(float value) {
        apply(EXPOSURE_KEY, value);
        exposure = value;
    }

    public synchronized float getShadowLevel() {
        return shadowLevel;
    }

    public synchronized void setShadowLevel(float value) {
        apply(SHADOWS_KEY, value);
        shadowLevel = value;
    }

    public synchronized float getHighlightsLevel() {
        return highlightsLevel;
    }

    public synchronized void setHighlightsLevel(float value) {
        apply(HIGHLIGHTS_KEY, value);
        highlightsLevel = value;
    }

    public synchronized float getLowLightAdaptation() {
        return lowLightAdaptation;
    }

    public synchronized void setLowLightAdaptation(float value) {
        apply(LOW_LIGHT_ADAPTATION_KEY, value);
        lowLightAdaptation = value;
    }

    public synchronized float getHighLightAdaptation() {
        return highLightAdaptation;
    }

    public synchronized void setHighLightAdaptation(float value) {
        apply(HIGH_LIGHT_ADAPTATION_KEY, value);
        highLightAdaptation = value;
    }

    private void apply(String key, float value) {
        if (Float.isNaN(value) || Float.isInfinite(value)) {
            throw new IllegalArgumentException(
                    "Post-processing value for " + key + " must be finite: " + value);
        }
        configWriter.accept(key, Float.toString(value));
    }
}
