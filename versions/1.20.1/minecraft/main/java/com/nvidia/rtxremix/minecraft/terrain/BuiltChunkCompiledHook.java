/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;

/**
 * Lets the section rebuild task tell its section that new compiled data is about to be published.
 * Minecraft 1.20.1 has no {@code setCompiled} method on a section to hook for this.
 * Implemented by {@code BuiltChunkMixin}.
 */
public interface BuiltChunkCompiledHook {
    void rtxremix$onCompiled(ChunkRenderDispatcher.CompiledChunk compiled);
}
