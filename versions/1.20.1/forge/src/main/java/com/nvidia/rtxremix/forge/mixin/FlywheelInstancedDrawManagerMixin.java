/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge.mixin;

import com.nvidia.rtxremix.forge.flywheel.FlywheelBridge;
import dev.engine_room.flywheel.backend.engine.instancing.InstancedDraw;
import dev.engine_room.flywheel.backend.engine.instancing.InstancedDrawManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * Mirrors Flywheel's per-frame instanced draws into the Remix scene.
 *
 * <p>At the head of {@code render}, {@code allDraws} holds every draw registered
 * so far (draws for instancers created this frame are appended after
 * {@code super.render} runs, so they are picked up one frame later). Each entry
 * pairs one pooled mesh with one material and is backed by an instancer holding
 * the live instance structs.
 */
@Mixin(value = InstancedDrawManager.class, remap = false)
public abstract class FlywheelInstancedDrawManagerMixin {

    @Shadow
    @Final
    private List<InstancedDraw> allDraws;

    @Inject(
            method = "render(Ldev/engine_room/flywheel/backend/engine/LightStorage;"
                    + "Ldev/engine_room/flywheel/backend/engine/embed/EnvironmentStorage;)V",
            at = @At("HEAD"),
            remap = false)
    private void rtxremix$submitInstancedDraws(CallbackInfo ci) {
        FlywheelBridge.onDrawManagerRender((InstancedDrawManager) (Object) this, this.allDraws);
    }

    @Inject(method = "delete()V", at = @At("HEAD"), remap = false)
    private void rtxremix$beforeDrawManagerDelete(CallbackInfo ci) {
        FlywheelBridge.onDrawManagerDelete((InstancedDrawManager) (Object) this);
    }
}
