/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge.mixin;

import dev.engine_room.flywheel.backend.engine.MeshPool;
import dev.engine_room.flywheel.api.model.Mesh;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Exposes the Flywheel mesh wrapped by a pooled mesh, so the CRT bridge can read
 * its vertices and indices once per unique (mesh, material) pair.
 */
@Mixin(value = MeshPool.PooledMesh.class, remap = false)
public interface FlywheelPooledMeshAccessor {

    @Accessor(value = "mesh", remap = false)
    Mesh rtxremix$mesh();
}
