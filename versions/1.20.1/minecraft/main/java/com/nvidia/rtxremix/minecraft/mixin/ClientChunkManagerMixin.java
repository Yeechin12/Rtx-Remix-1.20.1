/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.terrain.WorldRendererTerrainAccess;
import com.nvidia.rtxremix.minecraft.terrain.SkippedSectionRebuilds;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ChunkStatus;

/**
 * Section rebuild bookkeeping raised by the client chunk manager while RTX capture is on.
 *
 * <p>Unlike 1.21.1 there is no chunk-apply/unload timing here: the integrated-server send pacing that
 * consumed those samples ({@code LocalChunkBatchPacing} via {@code ChunkDataSenderMixin}) is not ported
 * to 1.20.1, which has no {@code PlayerChunkSender} to pace, so timing every chunk would be pure cost
 * with no reader.
 */
@Mixin(ClientChunkCache.class)
public abstract class ClientChunkManagerMixin {

    /**
     * Drops section rebuilds requested only because the client light engine changed a
     * section's light.
     *
     * <p>Vanilla re-meshes such a section so its baked lightmap follows. While RTX is enabled
     * the section builder captures every section for Remix and reports its blocks invisible
     * to vanilla, so vanilla's section buffers are empty and Remix terrain carries no baked
     * light; the rebuild would only recapture identical geometry, publish an identical page,
     * and retire the old one. The gate is the capture gate SectionBuilderMixin latches, not
     * whether Remix is drawing the world: vanilla has no terrain geometry to relight whenever
     * capture is on, including with world rendering toggled off or the renderer
     * uninitialized. Toggling RTX off reloads the world renderer, which rebuilds every
     * section with vanilla light again.
     *
     * <p>While the client light storage publishes its live map ({@link LightStorageMixin})
     * the notifications never reach this hook: that mixin cancels notifyChanges and counts
     * the pass's pending notifications itself. This hook covers the kill-switch path and the
     * passes that publish a real copy.
     */
    @Inject(method = "onLightUpdate", at = @At("HEAD"), cancellable = true)
    private void rtxremix$skipLightOnlyRebuild(LightLayer type, SectionPos pos, CallbackInfo ci) {
        if (MinecraftRuntime.isRtxEnabled()) {
            SkippedSectionRebuilds.recordLightOnly();
            ci.cancel();
        }
    }

    /**
     * A same-position reload replaces the WorldChunk's contents in place and fires no
     * CHUNK_UNLOAD, so the neighbour slots whose region snapshot holds the old content must
     * forget the column before the reload's re-flags arrive, or they would be dropped as
     * already captured. Slot reuse by another position and unload() are covered by the loader
     * CHUNK_UNLOAD event.
     */
    @Inject(method = "replaceWithPacketData", at = @At("HEAD"))
    private void rtxremix$invalidateNeighboursOnInPlaceReload(
            int x,
            int z,
            FriendlyByteBuf buf,
            CompoundTag nbt,
            Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> consumer,
            CallbackInfoReturnable<LevelChunk> cir) {
        if (!MinecraftRuntime.isRtxEnabled()) {
            return;
        }
        ClientChunkCache self = (ClientChunkCache) (Object) this;
        if (self.getChunk(x, z, ChunkStatus.FULL, false) == null) {
            return;
        }
        if (Minecraft.getInstance().levelRenderer instanceof WorldRendererTerrainAccess access) {
            access.rtxremix$onNeighbourColumnInvalidated(x, z);
        }
    }
}
