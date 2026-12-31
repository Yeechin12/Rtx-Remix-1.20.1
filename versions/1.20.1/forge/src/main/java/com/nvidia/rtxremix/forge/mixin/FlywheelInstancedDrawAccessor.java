/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge.mixin;

import dev.engine_room.flywheel.backend.engine.instancing.InstancedDraw;
import dev.engine_room.flywheel.backend.engine.instancing.InstancedInstancer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Exposes the instancer a Flywheel {@code InstancedDraw} draws its instances from.
 */
@Mixin(value = InstancedDraw.class, remap = false)
public interface FlywheelInstancedDrawAccessor {

    @Accessor(value = "instancer", remap = false)
    InstancedInstancer<?> rtxremix$instancer();
}
