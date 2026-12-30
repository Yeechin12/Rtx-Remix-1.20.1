/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.terrain.capture.SectionBuildConcurrency;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * Caps the section-builder buffer pool, and with it the number of chunk
 * sections that build concurrently. Vanilla sizes the pool from the logical
 * CPU count; {@link SectionBuildConcurrency} decides how many of those to allocate.
 *
 * <p>Minecraft 1.20.1 sizes it in the {@code ChunkRenderDispatcher} constructor as
 * {@code Math.max(1, Math.min(cpuCount, memoryLimit))}: the second {@code Math.max}
 * call (ordinal 1) is that expression, and its second argument is the pool size.
 */
@Mixin(ChunkRenderDispatcher.class)
public abstract class BlockBufferBuilderPoolMixin {
    private static final String rtxremix$INIT =
            "<init>(Lnet/minecraft/client/multiplayer/ClientLevel;"
                    + "Lnet/minecraft/client/renderer/LevelRenderer;"
                    + "Ljava/util/concurrent/Executor;"
                    + "ZLnet/minecraft/client/renderer/ChunkBufferBuilderPack;"
                    + "I)V";

    @ModifyArg(
            method = rtxremix$INIT,
            at = @At(value = "INVOKE", target = "Ljava/lang/Math;max(II)I", ordinal = 1),
            index = 1)
    private int rtxremix$capSectionBuilders(int poolSize) {
        return SectionBuildConcurrency.cap(poolSize);
    }
}
