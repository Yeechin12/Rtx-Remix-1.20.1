/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge.mixin;

import dev.engine_room.flywheel.backend.engine.BaseInstancer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.ArrayList;

/**
 * Exposes the visible instance and handle lists of Flywheel's {@code BaseInstancer}.
 * Only loaded when Flywheel is present (the target class is supplied by Flywheel).
 */
@Mixin(value = BaseInstancer.class, remap = false)
public interface FlywheelBaseInstancerAccessor {

    @Accessor(value = "instances", remap = false)
    ArrayList<Object> rtxremix$instances();

    @Accessor(value = "handles", remap = false)
    ArrayList<Object> rtxremix$handles();
}
