/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge.mixin;

import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import dev.engine_room.flywheel.api.backend.Backend;
import dev.engine_room.flywheel.backend.Backends;
import dev.engine_room.flywheel.impl.BackendManagerImpl;
import dev.engine_room.flywheel.impl.FlwConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Picks Flywheel's instancing backend when Remix is active.
 *
 * <p>Flywheel 1.0.5 defaults to the indirect backend (GPU-driven multi-draw),
 * whose draws bypass this mod's Flywheel bridge. The instancing backend is the
 * one the bridge mirrors into the Remix scene, so when the user left the
 * backend on DEFAULT (or on the indirect default) the bridge would stay idle.
 * An explicitly configured backend is left untouched.
 */
@Mixin(value = BackendManagerImpl.class, remap = false)
public abstract class FlywheelBackendChoiceMixin {

    @Redirect(
            method = "chooseBackend()V",
            at = @At(
                    value = "INVOKE",
                    target = "Ldev/engine_room/flywheel/impl/FlwConfig;backend()"
                            + "Ldev/engine_room/flywheel/api/backend/Backend;"),
            remap = false,
            require = 0)
    private static Backend rtxremix$preferInstancingBackend(FlwConfig config) {
        Backend configured = config.backend();
        if (!MinecraftRuntime.isRtxEnabled()) return configured;
        if (configured != BackendManagerImpl.defaultBackend()) return configured;
        if (!Backends.INSTANCING.isSupported()) return configured;
        return Backends.INSTANCING;
    }
}
