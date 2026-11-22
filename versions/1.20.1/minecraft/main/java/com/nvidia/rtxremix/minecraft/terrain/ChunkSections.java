/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;

/** A chunk's sections as {@link SeededSurfaceScan} reads them. */
public record ChunkSections(ChunkAccess chunk) implements SeededSurfaceScan.Sections<BlockState> {

    /**
     * Whether the chunk's section at {@code sectionY} holds only air. Later Minecraft versions have this on
     * the chunk itself; 1.20.1 has only the per-section query. A section outside the chunk's height is empty.
     */
    public static boolean isSectionEmpty(ChunkAccess chunk, int sectionY) {
        int index = sectionY - chunk.getMinSection();
        return index < 0 || index >= chunk.getSectionsCount() || chunk.getSection(index).hasOnlyAir();
    }

    @Override
    public boolean isEmpty(int index) {
        return chunk.getSection(index).hasOnlyAir();
    }

    @Override
    public BlockState state(int index, int localX, int localY, int localZ) {
        return chunk.getSection(index).getBlockState(localX, localY, localZ);
    }
}
