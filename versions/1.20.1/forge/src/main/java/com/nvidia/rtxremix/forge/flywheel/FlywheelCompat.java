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

    private static boolean initialized;
    private static boolean available;

    private FlywheelCompat() {}

    /** Called once during client bootstrap. Never throws. */
    public static void bootstrap() {
        if (initialized) return;
        initialized = true;
        try {
            ClassLoader loader = FlywheelCompat.class.getClassLoader();
            Class.forName(ENGINE_CLASS, false, loader);
            Class.forName(DRAW_MANAGER_CLASS, false, loader);
            available = true;
            LOGGER.info("Flywheel detected: Create/Flywheel instanced visuals are mirrored into the Remix scene");
        } catch (Throwable missing) {
            available = false;
            LOGGER.info("Flywheel not installed: Flywheel visual bridge stays idle");
        }
    }

    public static boolean isAvailable() {
        return available;
    }
}
