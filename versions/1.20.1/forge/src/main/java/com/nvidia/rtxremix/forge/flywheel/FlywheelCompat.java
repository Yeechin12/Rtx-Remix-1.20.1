/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge.flywheel;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Detects whether Flywheel (usually embedded in Create) is present in the running
 * client. Kept free of Flywheel type references so it is safe to call when
 * Flywheel is not installed; the actual bridge is wired by mixins that Mixin
 * only applies when their Flywheel target classes exist.
 */
public final class FlywheelCompat {

    private static final Logger LOGGER = LoggerFactory.getLogger("rtxremix-flywheel");
    private static final String ENGINE_CLASS = "dev.engine_room.flywheel.api.backend.Engine";
    private static final String DRAW_MANAGER_CLASS =
            "dev.engine_room.flywheel.backend.engine.instancing.InstancedDrawManager";

    private static volatile boolean initialized;

    private FlywheelCompat() {}

    /** Called once during client bootstrap. Never throws. */
    public static synchronized void bootstrap() {
        if (initialized) return;
        initialized = true;
        try {
            ClassLoader loader = FlywheelCompat.class.getClassLoader();
            Class.forName(ENGINE_CLASS, false, loader);
            Class.forName(DRAW_MANAGER_CLASS, false, loader);
            // Presence only: whether the bridge hooks actually applied (and the
            // Flywheel version is compatible) is confirmed by the bridge's own
            // one-time hook diagnostics, not by this probe.
            LOGGER.info("Flywheel detected: bridge hooks will mirror Create/Flywheel instanced visuals if they apply");
        } catch (Throwable missing) {
            LOGGER.info("Flywheel not installed: Flywheel visual bridge stays idle");
        }
    }
}
