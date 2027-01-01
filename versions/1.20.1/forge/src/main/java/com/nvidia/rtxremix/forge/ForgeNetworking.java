/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge;

import com.nvidia.rtxremix.minecraft.MinecraftNetworking;
import com.nvidia.rtxremix.minecraft.MinecraftPlatform;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconUpdatePayload;
import java.util.Optional;
import java.util.function.Supplier;
import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

/** Forge transport for shared gameplay payloads on the legacy SimpleChannel. */
public final class ForgeNetworking {
    private static final String PROTOCOL = "1";
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(MinecraftPlatform.RESOURCE_NAMESPACE, "main"),
            () -> PROTOCOL,
            // Accept peers without the channel (vanilla servers/clients) so
            // installing this mod does not lock the client out of servers
            // that do not run it; peers with the channel must match PROTOCOL.
            version -> PROTOCOL.equals(version)
                    || NetworkRegistry.ABSENT.equals(version)
                    || NetworkRegistry.ACCEPTVANILLA.equals(version),
            version -> PROTOCOL.equals(version)
                    || NetworkRegistry.ABSENT.equals(version)
                    || NetworkRegistry.ACCEPTVANILLA.equals(version));

    private ForgeNetworking() {
    }

    public static void register() {
        CHANNEL.registerMessage(
                0,
                CopperBeaconUpdatePayload.class,
                (payload, buffer) -> payload.encode(buffer),
                CopperBeaconUpdatePayload::decode,
                (payload, contextSupplier) -> {
                    NetworkEvent.Context context = contextSupplier.get();
                    ServerPlayer sender = context.getSender();
                    context.enqueueWork(() -> {
                        if (sender != null) {
                            MinecraftNetworking.handleServerPayload(sender, payload);
                        }
                    });
                    context.setPacketHandled(true);
                },
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
    }

    public static void installClientSender(Supplier<Connection> connection) {
        MinecraftNetworking.installClientSender(payload -> {
            Connection remote = connection.get();
            if (remote != null && CHANNEL.isRemotePresent(remote)) {
                CHANNEL.sendToServer(payload);
            }
        });
    }
}
