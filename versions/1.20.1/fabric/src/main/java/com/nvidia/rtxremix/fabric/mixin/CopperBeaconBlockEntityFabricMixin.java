/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric.mixin;

import com.nvidia.rtxremix.minecraft.block.CopperBeaconBlockEntity;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerFactory;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;

/** Adds Fabric's menu-opening payload contract to the shared block entity. */
@Mixin(CopperBeaconBlockEntity.class)
abstract class CopperBeaconBlockEntityFabricMixin
        implements ExtendedScreenHandlerFactory {
    /** Fabric 0.92 writes the opening data into the packet buffer itself. */
    @Override
    public void writeScreenOpeningData(ServerPlayer player, FriendlyByteBuf buffer) {
        ((CopperBeaconBlockEntity) (Object) this).getScreenOpeningData(player).encode(buffer);
    }
}
