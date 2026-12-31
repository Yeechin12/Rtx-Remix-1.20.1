/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge.mixin;

import com.nvidia.rtxremix.forge.flywheel.FlywheelBridge;
import dev.engine_room.flywheel.api.backend.RenderContext;
import dev.engine_room.flywheel.backend.engine.EngineImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Captures the per-frame Flywheel render context (render origin + time) that the
 * Remix instance bridge needs, and clears bridge state when the engine goes away
 * (world unload, renderer fallback).
 */
@Mixin(value = EngineImpl.class, remap = false)
public abstract class FlywheelEngineImplMixin {

    @Inject(
            method = "render(Ldev/engine_room/flywheel/api/backend/RenderContext;)V",
            at = @At("HEAD"),
            remap = false)
    private void rtxremix$beforeEngineRender(RenderContext context, CallbackInfo ci) {
        FlywheelBridge.onEngineRender((EngineImpl) (Object) this, context);
    }

    @Inject(method = "delete()V", at = @At("HEAD"), remap = false)
    private void rtxremix$beforeEngineDelete(CallbackInfo ci) {
        FlywheelBridge.onEngineDelete((EngineImpl) (Object) this);
    }
}
