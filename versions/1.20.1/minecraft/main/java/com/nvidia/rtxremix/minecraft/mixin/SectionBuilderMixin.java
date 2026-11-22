/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.nvidia.rtxremix.minecraft.terrain.capture.SectionBuildCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ChunkBufferBuilderPack;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Intercepts chunk section builds to capture block/fluid mesh data for
 * RTX Remix <b>inline</b>, piggybacking on MC's own block loop instead
 * of running a separate pass.
 *
 * <p>Minecraft 1.20.1 has no separate section compiler: the block loop is
 * {@code ChunkRenderDispatcher.RenderChunk.RebuildTask.compile}. It makes the
 * same three calls the later {@code SectionCompiler} makes, so the same three
 * redirects apply:
 *
 * <ul>
 *   <li>{@code isSolidRender} redirect: captures opacity bitmap,
 *       face masks, and light entries for every block, and emits the
 *       block's model quads directly to the Remix interleaved buffer.</li>
 *   <li>{@code getRenderShape} redirect: reports every block invisible while
 *       capturing, so vanilla skips its layer buffers, matrix stack, and
 *       {@code renderBatched} for geometry that is never drawn.</li>
 *   <li>{@code renderLiquid} redirect: emits fluid quads directly,
 *       skipping GL vertex generation.</li>
 *   <li>RETURN inject: finalises the section mesh data and enqueues it
 *       for the render thread.</li>
 * </ul>
 */
@Mixin(ChunkRenderDispatcher.RenderChunk.RebuildTask.class)
public abstract class SectionBuilderMixin {
    private static final String rtxremix$COMPILE_METHOD =
            "compile(FFFLnet/minecraft/client/renderer/ChunkBufferBuilderPack;)"
                    + "Lnet/minecraft/client/renderer/chunk/ChunkRenderDispatcher$RenderChunk$RebuildTask$CompileResults;";

    /** The section this task rebuilds: the synthetic outer-instance field of the inner class. */
    @Shadow
    @Final
    private ChunkRenderDispatcher.RenderChunk field_20839;

    /** The region snapshot; still set at the head of {@code compile}, which clears it. */
    @Shadow
    protected RenderChunkRegion region;

    // HEAD: init per-section emission state
    @Inject(method = rtxremix$COMPILE_METHOD, at = @At("HEAD"))
    private void rtxremix$onBuildHead(
            float cameraX,
            float cameraY,
            float cameraZ,
            ChunkBufferBuilderPack buffers,
            CallbackInfoReturnable<?> cir) {
        SectionBuildCapture.begin(
                SectionPos.of(field_20839.getOrigin()),
                this.region,
                Minecraft.getInstance().getBlockRenderer());
    }

    // isSolidRender: capture opacity / face masks / lights / quads
    @Redirect(method = rtxremix$COMPILE_METHOD,
              at = @At(value = "INVOKE",
                       target = "Lnet/minecraft/world/level/block/state/BlockState;isSolidRender(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Z"))
    private boolean rtxremix$captureBlock(BlockState state, BlockGetter world, BlockPos pos) {
        return SectionBuildCapture.captureBlock(state, world, pos);
    }

    // While capturing, the block's quads were already emitted above, so vanilla's raster
    // path for it (layer buffer, matrix stack, renderBatched) is dead work. Reporting the
    // block invisible makes vanilla skip all of it.
    @Redirect(method = rtxremix$COMPILE_METHOD,
              at = @At(value = "INVOKE",
                       target = "Lnet/minecraft/world/level/block/state/BlockState;getRenderShape()Lnet/minecraft/world/level/block/RenderShape;"))
    private RenderShape rtxremix$renderTypeForVanilla(BlockState state) {
        return SectionBuildCapture.renderShapeForVanilla(state);
    }

    // renderLiquid: emit fluid quads for Remix, skip GL
    @Redirect(method = rtxremix$COMPILE_METHOD,
              at = @At(value = "INVOKE",
                       target = "Lnet/minecraft/client/renderer/block/BlockRenderDispatcher;renderLiquid(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/BlockAndTintGetter;Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)V"))
    private void rtxremix$redirectFluid(BlockRenderDispatcher brm,
            BlockPos pos, BlockAndTintGetter world, VertexConsumer consumer,
            BlockState blockState, FluidState fluidState) {
        SectionBuildCapture.renderFluid(
                brm, pos, world, consumer, blockState, fluidState);
    }

    // RETURN: finalise mesh data and enqueue
    @Inject(method = rtxremix$COMPILE_METHOD, at = @At("RETURN"))
    private void rtxremix$onBuildReturn(
            float cameraX,
            float cameraY,
            float cameraZ,
            ChunkBufferBuilderPack buffers,
            CallbackInfoReturnable<?> cir) {
        SectionBuildCapture.end(SectionPos.of(field_20839.getOrigin()));
    }
}
