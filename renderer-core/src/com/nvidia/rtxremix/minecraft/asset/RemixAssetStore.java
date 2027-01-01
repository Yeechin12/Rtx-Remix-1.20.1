/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.RemixAPI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Generic singleton store for Remix assets. Generates random 64-bit hashes
 * internally, provides collision-free registration via {@link ConcurrentHashMap},
 * and drains leaked assets and deleted entries on {@link #gc()}.
 *
 * <p>The map holds a strong reference to every registered asset until it is
 * destroyed (destroyed assets remove themselves; {@link #gc()} also sweeps any
 * deleted entry that missed that). That is deliberate: a live asset whose Java
 * owner dropped it may still be referenced by the native scene, so letting the
 * collector reclaim it would not make destroying it safe. The cost is that the
 * phantom-reference leak detector in {@link RemixAssetBase} cannot fire for an
 * asset still in this map — it is a backstop for assets removed from the map
 * without destroy (for example a destroyAll whose native destroy failed), not
 * a detector for forgotten destroys. A forgotten destroy grows this map and
 * the native handle set until {@link #destroyAll()}.
 *
 * <p>{@link #create} and {@link #destroyAll} hold the same lifecycle lock, so a
 * create either completes before a destroyAll (and is destroyed by it) or runs
 * after it and is rejected because the store is closed; it can never return an
 * asset the destroyAll already deleted, and destroyAll can never drop a
 * concurrently created live asset from the map. Per-asset C API calls are additionally
 * serialized by each asset's own {@code ReentrantReadWriteLock}.
 *
 * @param <T> concrete asset type extending {@link RemixAssetBase}
 */
public abstract class RemixAssetStore<T extends RemixAssetBase> {

    private static final Logger LOGGER = LoggerFactory.getLogger(RemixAssetStore.class);
    private static final int MAX_HASH_RETRIES = 64;
    /** Bounded retries for destroying a leaked handle before giving up on it. */
    private static final int MAX_LEAK_DESTROY_ATTEMPTS = 3;
    /** gc() runs per frame; the deleted-entry sweep only needs to run occasionally. */
    private static final int SWEEP_EVERY_GC_CALLS = 64;

    protected final ConcurrentHashMap<Long, T> assets = new ConcurrentHashMap<>();
    protected final ConcurrentLinkedQueue<LeakRecord> livingDeadAssets = new ConcurrentLinkedQueue<>();
    protected final RemixAPI api;
    private final Object lifecycleLock = new Object();
    private boolean closed;
    private int gcCallsSinceSweep;

    protected RemixAssetStore(RemixAPI api) {
        this.api = api;
    }

    /**
     * The only way to create assets. Generates a random collision-free 64-bit
     * hash, calls the asset's package-private {@code create()}, and registers
     * it in the map.
     *
     * @return the same asset, now in ALIVE state with its hash assigned
     */
    public T create(T asset, boolean disposeData) {
        synchronized (lifecycleLock) {
            if (closed) {
                throw new IllegalStateException(
                        "Cannot create an asset in a store that has been destroyed");
            }
            long hash = nextHash();

            int retries = 0;
            while (assets.putIfAbsent(hash, asset) != null) {
                retries++;
                if (retries > MAX_HASH_RETRIES) {
                    throw new IllegalStateException("Hash collision limit exceeded after "
                            + MAX_HASH_RETRIES + " random retries");
                }
                hash = nextHash();
            }

            try {
                asset.create(api, hash, disposeData);
                asset.registerCleaner(this::reportLeak, this::reportDeletion);
            } catch (RuntimeException e) {
                assets.remove(hash, asset);
                if (asset.getHandle() != 0) {
                    // Creation succeeded but registration failed: destroy the asset
                    // rather than leaving an unregistered native handle behind.
                    try {
                        asset.destroy(DeletionReason.DIRECT_REQUEST);
                    } catch (RuntimeException destroyError) {
                        e.addSuppressed(destroyError);
                        LOGGER.warn("Failed to destroy asset after registration failure; "
                                + "the native handle may leak", destroyError);
                    }
                }
                throw e;
            }
            return asset;
        }
    }

    /**
     * Convenience overload: {@code disposeData} defaults to {@code true}.
     */
    public T create(T asset) {
        return create(asset, true);
    }

    private static long nextHash() {
        long h = ThreadLocalRandom.current().nextLong();
        return h != 0 ? h : 1;
    }

    /**
     * Drains leaked asset handles without a full map sweep.
     * Cheap enough to call every frame. A handle whose destroy fails is retried
     * on later calls (bounded by {@link #MAX_LEAK_DESTROY_ATTEMPTS}); one failure
     * never drops the leaks queued behind it.
     */
    public void drainLeaks() {
        List<LeakRecord> retry = null;
        LeakRecord leak;
        while ((leak = livingDeadAssets.poll()) != null) {
            boolean destroyed = leak.handle() == 0;
            if (!destroyed) {
                try {
                    destroyLeakedHandle(api, leak.handle());
                    destroyed = true;
                } catch (RuntimeException e) {
                    if (leak.attempts() + 1 < MAX_LEAK_DESTROY_ATTEMPTS) {
                        LOGGER.warn("Failed to destroy leaked handle (hash=0x{}), will retry: {}",
                                Long.toHexString(leak.hash()), e.getMessage());
                        if (retry == null) retry = new ArrayList<>();
                        retry.add(leak.withAttempt());
                    } else {
                        LOGGER.error("Giving up on leaked handle (hash=0x{}) after {} attempts; "
                                        + "the native handle may leak",
                                Long.toHexString(leak.hash()), MAX_LEAK_DESTROY_ATTEMPTS, e);
                        destroyed = true;
                    }
                }
            }
            if (destroyed) {
                removeIfStillLeaked(leak);
            }
        }
        if (retry != null) {
            livingDeadAssets.addAll(retry);
        }
    }

    /** Removes the map entry only if it is still the leaked asset, not a newer one. */
    private void removeIfStillLeaked(LeakRecord leak) {
        T current = assets.get(leak.hash());
        if (current != null && (current.getHandle() == leak.handle() || current.isDeleted())) {
            assets.remove(leak.hash(), current);
        }
    }

    /**
     * Drains leaked handles every call and, every {@link #SWEEP_EVERY_GC_CALLS}
     * calls, sweeps map entries whose asset is already deleted (destroyed assets
     * normally remove themselves; this catches any that could not).
     */
    public void gc() {
        drainLeaks();
        if (++gcCallsSinceSweep >= SWEEP_EVERY_GC_CALLS) {
            gcCallsSinceSweep = 0;
            sweepDeleted();
        }
    }

    private void sweepDeleted() {
        for (Map.Entry<Long, T> entry : assets.entrySet()) {
            if (entry.getValue().isDeletedFast()) {
                assets.remove(entry.getKey(), entry.getValue());
            }
        }
    }

    /**
     * Destroys all ALIVE assets, drains leaked assets, sweeps deleted entries, and closes
     * the store: later creates are rejected instead of resurrecting assets into a
     * store nobody will drain again. Holds the lifecycle lock throughout, so it
     * cannot interleave with {@link #create}.
     */
    public void destroyAll() {
        synchronized (lifecycleLock) {
            closed = true;
            Object[] snapshot = assets.values().toArray();
            for (Object value : snapshot) {
                @SuppressWarnings("unchecked")
                T asset = (T) value;
                // Also revisit deleted assets whose data disposal failed earlier.
                if (!asset.isDeleted() || !asset.isDataDisposed()) {
                    try {
                        asset.destroy(DeletionReason.DIRECT_REQUEST);
                    } catch (RuntimeException e) {
                        LOGGER.warn("Error destroying asset during shutdown: {}", e.getMessage());
                    }
                }
            }
            // Nobody drains this store again after shutdown, so run the bounded
            // leak retries to completion here instead of requeueing them.
            for (int i = 0; i <= MAX_LEAK_DESTROY_ATTEMPTS && !livingDeadAssets.isEmpty(); i++) {
                drainLeaks();
            }
            sweepDeleted();
            // Entries whose native destroy failed stay in the map (still owning
            // their handle) so a repeated destroyAll can retry them, instead of
            // clear() dropping the last Java owner of a live native handle.
        }
    }

    public int size() {
        return assets.size();
    }

    void reportLeak(Long hash, Long handle) {
        livingDeadAssets.add(new LeakRecord(hash, handle));
    }

    private void reportDeletion(Long hash, RemixAssetBase asset) {
        assets.remove(hash, asset);
    }

    /**
     * Subclasses provide the correct destroy call for leaked handles
     * (the asset object is already GC'd, so we only have the raw handle).
     */
    protected abstract void destroyLeakedHandle(RemixAPI api, long handle);
}
