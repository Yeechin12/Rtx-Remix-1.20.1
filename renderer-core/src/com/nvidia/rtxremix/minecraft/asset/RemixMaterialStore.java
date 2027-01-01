/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.RemixAPI;

import java.util.List;

/**
 * Singleton store for {@link RemixMaterial} handles. Materials are long lived,
 * built once per atlas, sprite or texture set as the texture managers come up,
 * and created and destroyed on the render thread.
 */
public class RemixMaterialStore extends RemixAssetStore<RemixMaterial> {

    private static volatile RemixMaterialStore INSTANCE;

    private RemixMaterialStore(RemixAPI api) { super(api); }

    /** Replaces the singleton, destroying the previous store's assets first. */
    public static synchronized void init(RemixAPI api) {
        shutdown();
        INSTANCE = new RemixMaterialStore(api);
    }

    public static RemixMaterialStore get() { return INSTANCE; }

    public void update(RemixMaterial material, MaterialInfo newInfo) {
        material.update(api, newInfo);
    }

    /** Updates a material and the texture list tracked for its lifetime. */
    public void update(RemixMaterial material, MaterialInfo newInfo, List<RemixTexture> newTextures) {
        material.update(api, newInfo, newTextures);
    }

    public static synchronized void shutdown() {
        RemixAssetStore<?> previous = INSTANCE;
        INSTANCE = null;
        if (previous != null) previous.destroyAll();
    }

    @Override
    protected void destroyLeakedHandle(RemixAPI api, long handle) {
        api.destroyMaterial(handle);
    }
}
