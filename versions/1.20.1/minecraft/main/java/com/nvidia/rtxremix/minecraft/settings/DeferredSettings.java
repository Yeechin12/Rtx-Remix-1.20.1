/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.settings;

import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Slider changes held until the slider is let go, for settings whose change is expensive to apply (a terrain
 * rebuild, say). Later Minecraft versions defer them inside the vanilla slider widget; 1.20.1's widget applies
 * every drag step, so the settings screens hold them here and the list flushes on mouse release and on close.
 *
 * <p>Render thread only. The latest value of a setting replaces an earlier pending one.
 */
final class DeferredSettings {
    private static final Map<String, Runnable> PENDING = new LinkedHashMap<>();

    private DeferredSettings() {
    }

    /** Holds a commit for {@code settingId}, replacing any pending one for the same setting. */
    static void queue(String settingId, Runnable commit) {
        PENDING.put(settingId, commit);
    }

    /**
     * Drops every pending change without applying it. Reset and Reset all call this first: a slider value
     * queued before the reset (keyboard adjustment produces no mouse release to flush it) must not be
     * applied over the reset values by the next flush.
     */
    static void clear() {
        PENDING.clear();
    }

    /** Applies every pending change, in the order the settings first became pending. */
    static void flush() {
        if (PENDING.isEmpty()) {
            return;
        }
        Runnable[] commits = PENDING.values().toArray(new Runnable[0]);
        PENDING.clear();
        for (Runnable commit : commits) {
            try {
                commit.run();
            } catch (Throwable t) {
                // One failing commit must not discard the rest of the pending changes with it.
                MinecraftRuntime.LOGGER.warn("Deferred setting failed to apply", t);
            }
        }
    }
}
