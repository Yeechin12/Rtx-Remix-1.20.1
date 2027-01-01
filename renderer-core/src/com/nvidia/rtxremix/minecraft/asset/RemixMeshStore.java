/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.RemixAPI;

/**
 * Singleton store for {@link RemixMesh} handles. Worker threads build the
 * vertex data, but every mesh here is created and destroyed on the render
 * thread, which is the only thread allowed to touch Remix scene assets.
 */
public class RemixMeshStore extends RemixAssetStore<RemixMesh> {

    private static volatile RemixMeshStore INSTANCE;

    private RemixMeshStore(RemixAPI api) { super(api); }

    /** Replaces the singleton, destroying the previous store's assets first. */
    public static synchronized void init(RemixAPI api) {
        shutdown();
        INSTANCE = new RemixMeshStore(api);
    }

    public static RemixMeshStore get() { return INSTANCE; }

    public static synchronized void shutdown() {
        RemixAssetStore<?> previous = INSTANCE;
        INSTANCE = null;
        if (previous != null) previous.destroyAll();
    }

    @Override
    protected void destroyLeakedHandle(RemixAPI api, long handle) {
        api.destroyMesh(handle);
    }
}
