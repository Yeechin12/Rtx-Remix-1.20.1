/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.MaterialInfo;
import com.nvidia.rtxremix.MaterialInfoOpaqueEXT;
import com.nvidia.rtxremix.MaterialInfoOpaqueSubsurfaceEXT;
import com.nvidia.rtxremix.MaterialInfoTranslucentEXT;
import com.nvidia.rtxremix.RemixAPI;

import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Wraps a single Remix material resource. Holds references to its constituent
 * {@link RemixTexture}s so the system can detect use-after-delete of textures
 * through a material.
 *
 * <p>Create via {@link RemixMaterialStore#create(RemixAssetBase)}.
 * Destroy via the public {@link #destroy()} method.
 */
public class RemixMaterial extends RemixAssetBase {

    private MaterialInfo materialInfo;
    private final List<RemixTexture> textures = new ArrayList<>();
    private final List<ByteBuffer> nativeBuffers = new ArrayList<>();

    public RemixMaterial(MaterialInfo materialInfo, List<RemixTexture> textures, List<ByteBuffer> nativeBuffers) {
        this.materialInfo = materialInfo;
        if (textures != null) this.textures.addAll(textures);
        if (nativeBuffers != null) this.nativeBuffers.addAll(nativeBuffers);
    }

    public RemixMaterial(MaterialInfo materialInfo) {
        this.materialInfo = materialInfo;
    }

    /** Snapshot of the tracked textures; later updates do not mutate the returned list. */
    public List<RemixTexture> getTextures() {
        rwLock.readLock().lock();
        try {
            return Collections.unmodifiableList(new ArrayList<>(textures));
        } finally {
            rwLock.readLock().unlock();
        }
    }

    /**
     * Updates the material in place. The tracked texture list is pruned to the
     * textures {@code newInfo} still references, and every tracked texture must
     * be alive. Texture handles in {@code newInfo} that were never tracked
     * cannot be validated here (there is no handle-to-texture registry, and some
     * callers build materials without a texture list); use
     * {@link #update(RemixAPI, MaterialInfo, List)} when the texture set changes.
     */
    void update(RemixAPI api, MaterialInfo newInfo) {
        rwLock.writeLock().lock();
        try {
            checkUpdatable(newInfo);
            checkTexturesAlive(textures);
            newInfo.hash = hash;
            api.updateMaterial(handle, newInfo);
            materialInfo = newInfo;
            Set<Long> referenced = referencedTextureHandles(newInfo);
            textures.removeIf(tex -> !referenced.contains(tex.getHandle()));
            Reference.reachabilityFence(newInfo);
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    /**
     * Updates the material in place and replaces the tracked texture list with
     * {@code newTextures}, so lifetime tracking follows the textures the new
     * material actually references. Every listed texture must be alive.
     */
    void update(RemixAPI api, MaterialInfo newInfo, List<RemixTexture> newTextures) {
        if (newTextures == null) throw new NullPointerException("newTextures");
        rwLock.writeLock().lock();
        try {
            checkUpdatable(newInfo);
            checkTexturesAlive(newTextures);
            newInfo.hash = hash;
            api.updateMaterial(handle, newInfo);
            materialInfo = newInfo;
            textures.clear();
            textures.addAll(newTextures);
            Reference.reachabilityFence(newInfo);
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    private void checkUpdatable(MaterialInfo newInfo) {
        if (handle <= 0 || deletionFlag != DeletionReason.NOT_DELETED) {
            throw new IllegalStateException("Cannot update a material that is not alive");
        }
        if (newInfo == null) throw new NullPointerException("newInfo");
    }

    private static void checkTexturesAlive(List<RemixTexture> candidates) {
        for (RemixTexture tex : candidates) {
            if (tex == null) throw new NullPointerException("texture");
            if (tex.isDeleted() || tex.getHandle() <= 0) {
                throw new IllegalStateException("Cannot use RemixTexture(hash=0x"
                        + Long.toHexString(tex.getHash()) + ") that is not alive ("
                        + tex.getDeletionFlag() + ")");
            }
        }
    }

    /** Every texture handle a MaterialInfo references, across its extension chain. */
    private static Set<Long> referencedTextureHandles(MaterialInfo info) {
        Set<Long> handles = new HashSet<>();
        addHandle(handles, info.albedoTexture);
        addHandle(handles, info.normalTexture);
        addHandle(handles, info.tangentTexture);
        addHandle(handles, info.emissiveTexture);
        MaterialInfoOpaqueEXT opaque = info.opaqueExt;
        if (opaque != null) {
            addHandle(handles, opaque.roughnessTexture);
            addHandle(handles, opaque.metallicTexture);
            addHandle(handles, opaque.heightTexture);
            MaterialInfoOpaqueSubsurfaceEXT subsurface = opaque.subsurfaceExt;
            if (subsurface != null) {
                addHandle(handles, subsurface.subsurfaceTransmittanceTexture);
                addHandle(handles, subsurface.subsurfaceThicknessTexture);
                addHandle(handles, subsurface.subsurfaceSingleScatteringAlbedoTexture);
                addHandle(handles, subsurface.subsurfaceRadiusTexture);
            }
        }
        MaterialInfoTranslucentEXT translucent = info.translucentExt;
        if (translucent != null) {
            addHandle(handles, translucent.transmittanceTexture);
        }
        return handles;
    }

    private static void addHandle(Set<Long> handles, long handle) {
        if (handle != 0) handles.add(handle);
    }

    @Override
    protected long doCreate(RemixAPI api, long hash) {
        checkTexturesAlive(textures);
        materialInfo.hash = hash;
        long result = api.createMaterial(materialInfo);
        Reference.reachabilityFence(nativeBuffers);
        Reference.reachabilityFence(materialInfo);
        return result;
    }

    @Override
    protected void doDestroy(RemixAPI api, long handle) {
        api.destroyMaterial(handle);
    }

    @Override
    protected void doDisposeData() {
        nativeBuffers.clear();
        textures.clear();
        materialInfo = null;
    }

    @Override
    protected String typeName() {
        return "RemixMaterial";
    }
}
