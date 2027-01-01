/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import com.nvidia.rtxremix.minecraft.terrain.BuiltChunkCompiledHook;
import com.nvidia.rtxremix.minecraft.terrain.capture.RegionSnapshotRelease;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.ChunkBufferBuilderPack;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Releases a rebuild task's region snapshot once the section build that read it has
 * returned. The worker running {@code doTask} is the region's only reader: {@code cancel} on the
 * render thread merely drops the task's reference, so the region captured at the start of
 * {@code doTask} is owned by this worker whichever branch vanilla takes, including the early
 * returns that never read it. A task cancelled before it ever runs leaves its region to the
 * collector, which only forgoes the reuse.
 *
 * <p>Minecraft 1.20.1 publishes a finished section by calling {@code compiled.set} inside the
 * {@code doTask} result handler; this mixin also tells the section's {@code BuiltChunkMixin} about
 * the compiled data at that point, which is where later versions have a {@code setCompiled}
 * method.
 */
@Mixin(ChunkRenderDispatcher.RenderChunk.RebuildTask.class)
public abstract class RebuildTaskMixin {
    @Shadow
    protected RenderChunkRegion region;

    @Shadow
    @Final
    private ChunkRenderDispatcher.RenderChunk this$1;

    private RenderChunkRegion rtxremix$consumed;

    /**
     * The lambda injection below is require = 0 across three runtime names, so a name mismatch on some
     * loader/mapping would disable it silently. The first hit logs once, which makes its absence from a
     * log positive evidence the injection never landed.
     */
    private static final java.util.concurrent.atomic.AtomicBoolean rtxremix$compiledHookLogged =
            new java.util.concurrent.atomic.AtomicBoolean();

    @Inject(method = "doTask", at = @At("HEAD"))
    private void rtxremix$captureRegion(ChunkBufferBuilderPack buffers, CallbackInfoReturnable<CompletableFuture<ChunkRenderDispatcher.ChunkTaskResult>> cir) {
        rtxremix$consumed = region;
    }

    @Inject(method = "doTask", at = @At("RETURN"))
    private void rtxremix$releaseRegion(ChunkBufferBuilderPack buffers, CallbackInfoReturnable<CompletableFuture<ChunkRenderDispatcher.ChunkTaskResult>> cir) {
        RenderChunkRegion consumed = rtxremix$consumed;
        rtxremix$consumed = null;
        if (consumed != null) {
            ((RegionSnapshotRelease) consumed).rtxremix$release();
        }
    }

    /**
     * The handler of the upload futures: {@code (compiledChunk, uploads, error) -> ...}, which
     * publishes the compiled data. Mixin's refmap does not remap lambda
     * selectors, so list every runtime name: the official-mapping name used in
     * development, the SRG name used by Forge production and the intermediary
     * name used by Fabric production. Only one of them exists at a time.
     */
    @Inject(method = {"lambda$doTask$1", "m_234472_", "method_23619"}, at = @At("HEAD"), require = 0)
    private void rtxremix$onCompiledPublished(
            ChunkRenderDispatcher.CompiledChunk compiled,
            java.util.List<?> uploads,
            Throwable error,
            CallbackInfoReturnable<ChunkRenderDispatcher.ChunkTaskResult> cir) {
        if (rtxremix$compiledHookLogged.compareAndSet(false, true)) {
            MinecraftRuntime.LOGGER.info("Section compiled hook active (RebuildTask upload handler)");
        }
        if (error != null || compiled == null) {
            // The upload failed or was cancelled: vanilla does not publish this compiled data as the
            // section's current state, so block-entity presence and empty-section removal must not be
            // updated from it either. (compiled can also be null here, which onCompiled cannot take.)
            return;
        }
        ((BuiltChunkCompiledHook) this$1).rtxremix$onCompiled(compiled);
    }
}
