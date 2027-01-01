/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.core;

import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.minecraft.asset.RemixInstanceStore;
import com.nvidia.rtxremix.minecraft.asset.RemixLightStore;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterialStore;
import com.nvidia.rtxremix.minecraft.asset.RemixMeshStore;
import com.nvidia.rtxremix.minecraft.asset.RemixTextureStore;

/** Owns the process-wide Remix asset stores used by one renderer scene. */
public final class RemixAssetStores implements AutoCloseable {
    private boolean closed;

    private RemixAssetStores() {
    }

    public static RemixAssetStores open(RemixAPI remixApi) {
        if (remixApi == null) {
            throw new NullPointerException("remixApi");
        }
        try {
            RemixMeshStore.init(remixApi);
            RemixInstanceStore.init(remixApi);
            RemixTextureStore.init(remixApi);
            RemixMaterialStore.init(remixApi);
            RemixLightStore.init(remixApi);
            return new RemixAssetStores();
        } catch (RuntimeException exception) {
            try {
                shutdownStores();
            } catch (RuntimeException shutdownFailure) {
                exception.addSuppressed(shutdownFailure);
            }
            throw exception;
        }
    }

    public void collectGarbage() {
        if (closed) {
            return;
        }
        RuntimeException failure = null;
        failure = runStep(failure, () -> {
            if (RemixMeshStore.get() != null) RemixMeshStore.get().gc();
        });
        failure = runStep(failure, () -> {
            if (RemixInstanceStore.get() != null) RemixInstanceStore.get().gc();
        });
        failure = runStep(failure, () -> {
            if (RemixTextureStore.get() != null) RemixTextureStore.get().gc();
        });
        failure = runStep(failure, () -> {
            if (RemixMaterialStore.get() != null) RemixMaterialStore.get().gc();
        });
        failure = runStep(failure, () -> {
            if (RemixLightStore.get() != null) RemixLightStore.get().gc();
        });
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        // Only mark closed once every store shut down, so a failed close
        // can be retried; each store is attempted regardless of the others.
        shutdownStores();
        closed = true;
    }

    private static void shutdownStores() {
        RuntimeException failure = null;
        failure = runStep(failure, RemixInstanceStore::shutdown);
        failure = runStep(failure, RemixMeshStore::shutdown);
        failure = runStep(failure, RemixLightStore::shutdown);
        failure = runStep(failure, RemixMaterialStore::shutdown);
        failure = runStep(failure, RemixTextureStore::shutdown);
        if (failure != null) {
            throw failure;
        }
    }

    private static RuntimeException runStep(RuntimeException failure, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException exception) {
            if (failure == null) {
                return exception;
            }
            failure.addSuppressed(exception);
        }
        return failure;
    }
}
