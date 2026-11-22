/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.capture;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;

/**
 * Interpolates a position inside a sprite's atlas rectangle from a 0..1 fraction of the sprite.
 * Minecraft 1.20.1's {@code TextureAtlasSprite.getU/getV} take sixteenths (0..16); later versions take the
 * fraction itself, which is what the capture code works in.
 */
public final class SpriteUv {
    private SpriteUv() {
    }

    public static float u(TextureAtlasSprite sprite, float fraction) {
        return sprite.getU(fraction * 16.0);
    }

    public static float v(TextureAtlasSprite sprite, float fraction) {
        return sprite.getV(fraction * 16.0);
    }
}
