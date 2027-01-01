/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

/**
 * Lightweight value pushed by the reference-queue thread when a leaked asset is
 * detected. The owning store drains these during its {@code gc()} sweep.
 */
public final class LeakRecord {
    private final long hash;
    private final long handle;
    private final int attempts;

    public LeakRecord(long hash, long handle) {
        this(hash, handle, 0);
    }

    private LeakRecord(long hash, long handle, int attempts) {
        this.hash = hash;
        this.handle = handle;
        this.attempts = attempts;
    }

    /** How many times destroying this handle has already failed. */
    public int attempts() {
        return attempts;
    }

    /** A copy recording one more failed destroy attempt, for bounded retry. */
    public LeakRecord withAttempt() {
        return new LeakRecord(hash, handle, attempts + 1);
    }

    public long hash() {
        return hash;
    }

    public long handle() {
        return handle;
    }
}
