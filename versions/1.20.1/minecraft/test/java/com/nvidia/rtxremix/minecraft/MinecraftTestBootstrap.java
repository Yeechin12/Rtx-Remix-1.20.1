/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;

/**
 * Initialises Minecraft's registries for unit tests that reach them. Minecraft 1.20.1 refuses a registry key
 * before bootstrap ("Not bootstrapped"); later versions do not.
 */
public final class MinecraftTestBootstrap {
    private static boolean done;

    private MinecraftTestBootstrap() {
    }

    public static synchronized void ensure() {
        if (!done) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            done = true;
        }
    }
}
