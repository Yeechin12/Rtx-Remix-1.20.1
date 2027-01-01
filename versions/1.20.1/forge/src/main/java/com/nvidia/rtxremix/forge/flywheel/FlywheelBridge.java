/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge.flywheel;

import com.nvidia.rtxremix.RemixAPI;
import com.nvidia.rtxremix.Transform;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import com.nvidia.rtxremix.minecraft.RemixRenderer;
import com.nvidia.rtxremix.minecraft.asset.RemixInstance;
import com.nvidia.rtxremix.minecraft.asset.RemixInstanceStore;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;
import com.nvidia.rtxremix.minecraft.asset.RemixMesh;
import com.nvidia.rtxremix.minecraft.asset.RemixMeshStore;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import com.nvidia.rtxremix.forge.mixin.FlywheelBaseInstancerAccessor;
import com.nvidia.rtxremix.forge.mixin.FlywheelInstancedDrawAccessor;
import com.nvidia.rtxremix.forge.mixin.FlywheelPooledMeshAccessor;
import dev.engine_room.flywheel.api.backend.RenderContext;
import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.material.Transparency;
import dev.engine_room.flywheel.backend.engine.BaseInstancer;
import dev.engine_room.flywheel.backend.engine.EngineImpl;
import dev.engine_room.flywheel.backend.engine.InstanceHandleImpl;
import dev.engine_room.flywheel.backend.engine.MeshPool;
import dev.engine_room.flywheel.backend.engine.instancing.InstancedDraw;
import dev.engine_room.flywheel.backend.engine.instancing.InstancedDrawManager;
import dev.engine_room.flywheel.backend.mixin.LevelRendererAccessor;
import dev.engine_room.flywheel.lib.material.StandardMaterialShaders;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Bridges Flywheel instanced rendering (Create's kinetic blocks, contraptions, ...)
 * into the Remix scene.
 *
 * <p>Flywheel draws its visuals with custom shaders and GPU instancing, bypassing
 * the baked-model and {@code VertexConsumer} paths the rest of this mod captures.
 * This bridge hooks the two points that expose everything needed:
 * {@code EngineImpl.render} (render origin + time) and
 * {@code InstancedDrawManager.render} (active draws: pooled mesh, material, and
 * the instancer holding the live instance structs). For every draw it keeps a
 * Remix mesh (mirror of the Flywheel mesh), a Remix material (the block-atlas
 * layer material matching the Flywheel material's cutout/translucency) and one
 * retained {@link RemixInstance} per visible Flywheel instance, updating the
 * instance transform each frame while it is moving (e.g. rotating shafts).
 *
 * <p>Threading: everything here runs on the render thread inside Flywheel's own
 * render call, which happens before Remix submits the frame.
 */
public final class FlywheelBridge {

    private static final Logger LOGGER = LoggerFactory.getLogger("rtxremix-flywheel");

    private static final FlywheelBridge INSTANCE = new FlywheelBridge();

    // Frame state captured by FlywheelEngineImplMixin and consumed when Flywheel renders its draws.
    private static RenderContext frameContext;
    private static int originX;
    private static int originY;
    private static int originZ;
    private static float renderSeconds;

    private FlywheelBridge() {}

    // ------------------------------------------------------------------
    // Mixin entry points
    // ------------------------------------------------------------------

    private static volatile boolean engineHookLogged;
    private static volatile boolean drawHookLogged;

    /**
     * Set after any entry point throws: the bridge then stays out of Flywheel's
     * render path for the rest of the session instead of throwing (or logging)
     * every frame. A version-drift {@link NoClassDefFoundError} lands here too.
     */
    private static volatile boolean disabled;

    public static boolean isDisabled() {
        return disabled;
    }

    private static volatile boolean backendOverrideLogged;

    /** One-time log for FlywheelBackendChoiceMixin forcing the instancing backend. */
    public static void logBackendOverrideOnce(Object configured) {
        if (backendOverrideLogged) return;
        backendOverrideLogged = true;
        LOGGER.info("[flywheel] Forcing Flywheel instancing backend under RTX "
                + "(configured/default backend {} is overridden, including an explicit "
                + "choice of the default; pick a non-default backend to opt out)",
                configured);
    }

    /** One-time self-disable after an entry-point failure. Never throws. */
    public static void disableAfterError(String entry, Throwable t) {
        if (disabled) return;
        disabled = true;
        LOGGER.error("[flywheel] Bridge disabled for this session after error in {}: {}",
                entry, t.toString(), t);
    }

    /** Best-effort cleanup after self-disable so mirrored instances do not linger. */
    private static void resetAfterDisable() {
        try {
            INSTANCE.reset("bridge disabled after error");
        } catch (Throwable ignored) {
            // Already disabled and logged; cleanup must not throw into Flywheel.
        }
    }

    /** Called at the head of {@code EngineImpl.render(RenderContext)}. */
    public static void onEngineRender(EngineImpl engine, RenderContext context) {
        if (disabled) return;
        try {
            if (!engineHookLogged) {
                engineHookLogged = true;
                LOGGER.info("[flywheel] EngineImpl.render hook is live (origin={}, partialTick={})",
                        engine == null ? "null" : engine.renderOrigin(),
                        context == null ? "null" : context.partialTick());
            }
            frameContext = context;
            if (engine == null || context == null) return;
            net.minecraft.core.Vec3i origin = engine.renderOrigin();
            if (origin != null) {
                originX = origin.getX();
                originY = origin.getY();
                originZ = origin.getZ();
            }
            int ticks = 0;
            if (context.renderer() instanceof LevelRendererAccessor accessor) {
                ticks = accessor.flywheel$getTicks();
            }
            renderSeconds = (ticks + context.partialTick()) / 20.0f;
        } catch (Throwable t) {
            disableAfterError("engine render hook", t);
            resetAfterDisable();
        }
    }

    /** Called at the head of {@code EngineImpl.delete()}. */
    public static void onEngineDelete(EngineImpl engine) {
        frameContext = null;
        try {
            INSTANCE.activeLevel = null;
            INSTANCE.reset("engine deleted");
        } catch (Throwable t) {
            disableAfterError("engine delete hook", t);
        }
    }

    /** Called at the head of {@code InstancedDrawManager.render(LightStorage, EnvironmentStorage)}. */
    public static void onDrawManagerRender(InstancedDrawManager manager, List<InstancedDraw> activeDraws) {
        if (disabled) return;
        try {
            if (!drawHookLogged) {
                drawHookLogged = true;
                LOGGER.info("[flywheel] InstancedDrawManager.render hook is live ({} draws registered)",
                        activeDraws == null ? -1 : activeDraws.size());
            }
            if (activeDraws == null) return;
            INSTANCE.submit(activeDraws);
        } catch (Throwable t) {
            disableAfterError("draw manager render hook", t);
            resetAfterDisable();
        }
    }

    /** Called at the head of {@code InstancedDrawManager.delete()}. */
    public static void onDrawManagerDelete(InstancedDrawManager manager) {
        try {
            INSTANCE.reset("draw manager deleted");
        } catch (Throwable t) {
            disableAfterError("draw manager delete hook", t);
        }
    }

    // ------------------------------------------------------------------
    // Per-frame submission
    // ------------------------------------------------------------------

    private Object activeLevel;
    private int lastAtlasRevision = -1;
    private long frame;

    /** Frames a failed resolve is cached before it is retried. */
    private static final long RETRY_FRAMES = 100;

    private final IdentityHashMap<InstancedDraw, DrawState> drawStates = new IdentityHashMap<>();
    /**
     * Flywheel Mesh -> (Flywheel Material -> entry); both keyed by identity.
     * Entries are stamped with the frame a live draw last used them and swept
     * when unseen, so the caches stay bounded by the live draw set.
     */
    private final IdentityHashMap<Object, IdentityHashMap<Object, MeshEntry>> meshCache = new IdentityHashMap<>();
    /** Flywheel Material -> atlas RemixMaterial entry (material owned by BlockTextureManager). */
    private final IdentityHashMap<Object, MaterialEntry> materialCache = new IdentityHashMap<>();
    private final IdentityHashMap<Object, DecoderEntry> decoders = new IdentityHashMap<>();
    private final float[] decodeOut = new float[12];
    /** Scratch set of meshes still referenced by live draw states/slots during a sweep. */
    private final IdentityHashMap<RemixMesh, Boolean> inUseMeshes = new IdentityHashMap<>();

    private int errorLogCount;
    private int materialFailureLogCount;
    private int meshFailureLogCount;
    private int decoderFailureLogCount;
    private boolean summaryLogged;
    private boolean submitLogged;
    private boolean createdSlotThisFrame;
    /** True once guard-hidden; avoids re-hiding every frame while a guard holds. */
    private boolean sceneHidden;

    private int guardLogMask;

    private void logGuardOnce(int bit, String message) {
        if ((guardLogMask & bit) != 0) return;
        guardLogMask |= bit;
        LOGGER.info("[flywheel] Bridge guard: {}", message);
    }

    private void submit(List<InstancedDraw> activeDraws) {
        // Every guard must leave the scene clean: mirrored instances from an
        // earlier frame must not linger as ghosts while a guard holds. With no
        // API to hide through (or the world gone) that means reset; with an API
        // it means hide once and keep state for when the guard lifts.
        RemixRenderer renderer = MinecraftRuntime.renderer();
        if (renderer == null || !renderer.isInitialized()) {
            logGuardOnce(1, "waiting for Remix renderer init");
            if (!drawStates.isEmpty()) reset("renderer unavailable");
            return;
        }
        RemixAPI api = renderer.getRemixApi();
        if (api == null) {
            logGuardOnce(2, "Remix API not available yet");
            if (!drawStates.isEmpty()) reset("Remix API unavailable");
            return;
        }
        if (!MinecraftRuntime.isRtxEnabled() || !MinecraftRuntime.isWorldEnabled()) {
            logGuardOnce(4, "RTX capture or world capture disabled, hiding mirrored instances");
            hideAllOnce(api);
            return;
        }
        RenderContext context = frameContext;
        if (context == null) {
            logGuardOnce(8, "no frame context yet (engine render hook not seen)");
            if (!drawStates.isEmpty() || activeLevel != null) {
                activeLevel = null;
                reset("frame context gone");
            }
            return;
        }
        Object level = context.level();
        if (level == null) {
            logGuardOnce(16, "render context has no level");
            if (!drawStates.isEmpty() || activeLevel != null) {
                activeLevel = null;
                reset("level gone");
            }
            return;
        }
        BlockTextureManager textures = BlockTextureManager.get();
        if (textures == null || !textures.isInitialized()) {
            logGuardOnce(32, "block texture manager not initialized yet");
            hideAllOnce(api);
            return;
        }
        if (RemixMeshStore.get() == null || RemixInstanceStore.get() == null) {
            logGuardOnce(64, "Remix mesh/instance stores not ready yet");
            hideAllOnce(api);
            return;
        }
        sceneHidden = false;

        if (level != activeLevel) {
            reset("world changed");
            activeLevel = level;
            lastAtlasRevision = textures.revision();
        } else if (textures.revision() != lastAtlasRevision) {
            reset("atlas rebuilt");
            lastAtlasRevision = textures.revision();
        }

        frame++;
        if (!submitLogged && !activeDraws.isEmpty()) {
            submitLogged = true;
            LOGGER.info("[flywheel] Processing {} Flywheel draw(s) this frame", activeDraws.size());
        }
        for (int i = 0, n = activeDraws.size(); i < n; i++) {
            InstancedDraw draw = activeDraws.get(i);
            if (draw == null || draw.deleted()) continue;
            DrawState state = drawStates.get(draw);
            if (state == null) {
                state = new DrawState();
                drawStates.put(draw, state);
            }
            state.seenFrame = frame;
            try {
                submitDraw(api, state, draw, textures);
            } catch (RuntimeException e) {
                reportError("draw submission", e);
            }
        }

        Iterator<Map.Entry<InstancedDraw, DrawState>> it = drawStates.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<InstancedDraw, DrawState> entry = it.next();
            if (entry.getValue().seenFrame != frame) {
                destroySlots(entry.getValue());
                it.remove();
            }
        }
        sweepCaches();

        if (createdSlotThisFrame && !summaryLogged) {
            summaryLogged = true;
            createdSlotThisFrame = false;
            int drawnStates = 0;
            int mirroredInstances = 0;
            for (DrawState state : drawStates.values()) {
                if (state.slots.isEmpty()) continue;
                drawnStates++;
                mirroredInstances += state.slots.size();
            }
            LOGGER.info("[flywheel] Mirroring {} Flywheel draw(s) with {} instance(s) into the Remix scene",
                    drawnStates, mirroredInstances);
        }
    }

    private void submitDraw(RemixAPI api, DrawState state, InstancedDraw draw, BlockTextureManager textures) {
        // Resolve every frame through the stamped caches (cheap identity hits):
        // a failed resolve is retried after RETRY_FRAMES and an externally
        // destroyed material/mesh is detected and rebuilt, instead of the draw
        // being pinned to its first source objects forever.
        Material material = draw.material();
        state.material = material == null ? null : resolveMaterial(material, textures);
        if (state.material == null) {
            state.mesh = null;
            destroySlots(state);
            return;
        }
        MeshPool.PooledMesh pooled = draw.mesh();
        if (pooled == null || pooled.isInvalid()) {
            state.mesh = null;
            destroySlots(state);
            return;
        }
        Object flywheelMesh = ((FlywheelPooledMeshAccessor) pooled).rtxremix$mesh();
        state.mesh = flywheelMesh == null ? null
                : resolveMesh(flywheelMesh, material, state.material, textures);
        if (state.mesh == null) {
            destroySlots(state);
            return;
        }
        Object instancerObject = ((FlywheelInstancedDrawAccessor) draw).rtxremix$instancer();
        if (!(instancerObject instanceof BaseInstancer)) {
            destroySlots(state);
            return;
        }
        BaseInstancer<?> instancer = (BaseInstancer<?>) instancerObject;
        FlywheelBaseInstancerAccessor instancerAccess = (FlywheelBaseInstancerAccessor) instancerObject;
        List<?> instances = instancerAccess.rtxremix$instances();
        List<?> handles = instancerAccess.rtxremix$handles();
        InstanceType<?> type = instancer.type;
        FlywheelInstanceDecoder decoder = resolveDecoder(type);
        if (decoder == null) {
            destroySlots(state);
            return;
        }

        RemixInstanceStore instanceStore = RemixInstanceStore.get();
        float[] out = decodeOut;
        for (int i = 0, n = handles.size(); i < n; i++) {
            Object handleObject = handles.get(i);
            if (!(handleObject instanceof InstanceHandleImpl<?> handle)) continue;
            int index = handle.index;
            if (index < 0 || index >= instances.size()) continue;
            Object instance = instances.get(index);
            if (instance == null) continue;

            Slot slot = state.slots.get(handleObject);
            if (slot != null && slot.instance.isDeletedFast()) {
                // Destroyed outside the bridge (store shutdown/rebuild): drop
                // the dead slot and recreate below instead of drawing it.
                state.slots.remove(handleObject);
                slot = null;
            }
            if (slot == null) {
                RemixInstance created = instanceStore.create(new RemixInstance(state.mesh));
                slot = new Slot(created, state.mesh);
                state.slots.put(handleObject, slot);
                createdSlotThisFrame = true;
            } else if (slot.mesh != state.mesh) {
                slot.instance.setMesh(state.mesh);
                slot.mesh = state.mesh;
            }
            slot.seenFrame = frame;
            if (!decoder.decode(instance, renderSeconds, originX, originY, originZ, out)) {
                // Do not leave the previous transform on screen as a ghost. A
                // never-drawn slot is simply not submitted; either way the next
                // successful decode re-adds it via drawFast.
                if (slot.hasMatrix) {
                    slot.instance.hideFromScene(api);
                    slot.hasMatrix = false;
                }
                continue;
            }
            if (!slot.hasMatrix || !sameMatrix(slot.transform.matrix, out)) {
                System.arraycopy(out, 0, slot.transform.matrix, 0, 12);
                slot.hasMatrix = true;
                slot.instance.setTransform(slot.transform);
            }
            slot.instance.drawFast(api);
        }

        if (!state.slots.isEmpty()) {
            Iterator<Map.Entry<Object, Slot>> it = state.slots.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Object, Slot> entry = it.next();
                if (entry.getValue().seenFrame != frame) {
                    destroySlot(entry.getValue());
                    it.remove();
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Resource resolution
    // ------------------------------------------------------------------

    private RemixMaterial resolveMaterial(Material material, BlockTextureManager textures) {
        Object key = material;
        MaterialEntry entry = materialCache.get(key);
        if (entry != null) {
            entry.lastSeenFrame = frame;
            if (!entry.failed && entry.material != null && !entry.material.isDeleted()) {
                return entry.material;
            }
            if (entry.failed && frame - entry.failedFrame < RETRY_FRAMES) return null;
            // Failed long enough ago to retry, or the cached atlas material was
            // destroyed outside the bridge: fall through and resolve again.
        } else {
            entry = new MaterialEntry();
            entry.lastSeenFrame = frame;
            materialCache.put(key, entry);
        }

        RemixMaterial result = null;
        try {
            if (material.shaders() == StandardMaterialShaders.DEFAULT
                    && material.texture() != null
                    && isBlockAtlas(material.texture())) {
                Transparency transparency = material.transparency();
                boolean translucent = transparency == Transparency.TRANSLUCENT
                        || transparency == Transparency.ORDER_INDEPENDENT;
                boolean opaque = transparency == Transparency.OPAQUE;
                if (translucent || opaque) {
                    int layer;
                    if (translucent) {
                        layer = material.blur() ? BlockTextureManager.L_GLASS : BlockTextureManager.L_TRANS;
                    } else if (material.cutout() == CutoutShaders.OFF) {
                        layer = BlockTextureManager.L_SOLID;
                    } else {
                        layer = BlockTextureManager.L_CUTOUT;
                    }
                    result = textures.getAtlasMaterial(layer);
                    if (result != null && result.isDeleted()) result = null;
                }
            }
        } catch (RuntimeException e) {
            reportError("material lookup", e);
        }
        if (result == null) {
            entry.material = null;
            entry.failed = true;
            entry.failedFrame = frame;
            if (materialFailureLogCount < 8) {
                materialFailureLogCount++;
                LOGGER.info("[flywheel] Skipping Flywheel material (texture={}, transparency={}, cutout={}, shaders={})",
                        material.texture(), material.transparency(), material.cutout(), material.shaders());
            }
            return null;
        }
        entry.material = result;
        entry.failed = false;
        return result;
    }

    private static boolean isBlockAtlas(ResourceLocation texture) {
        return InventoryMenu.BLOCK_ATLAS.equals(texture);
    }

    private RemixMesh resolveMesh(Object flywheelMesh, Material material,
                                  RemixMaterial remixMaterial, BlockTextureManager textures) {
        IdentityHashMap<Object, MeshEntry> byMaterial = meshCache.get(flywheelMesh);
        if (byMaterial == null) {
            byMaterial = new IdentityHashMap<>();
            meshCache.put(flywheelMesh, byMaterial);
        }
        MeshEntry entry = byMaterial.get(material);
        if (entry != null) {
            entry.lastSeenFrame = frame;
            if (!entry.failed && entry.mesh != null && !entry.mesh.isDeleted()) {
                return entry.mesh;
            }
            if (entry.failed && frame - entry.failedFrame < RETRY_FRAMES) return null;
            // Retry a stale failure, or rebuild a mesh destroyed outside the
            // bridge (already deleted, so nothing to destroy here; slots still
            // referencing it migrate to the rebuilt mesh before drawing).
            entry.mesh = null;
            entry.failed = false;
        } else {
            entry = new MeshEntry();
            entry.lastSeenFrame = frame;
            byMaterial.put(material, entry);
        }
        try {
            RemixMesh raw = FlywheelMeshBuilder.build(
                    (dev.engine_room.flywheel.api.model.Mesh) flywheelMesh, remixMaterial, textures);
            if (raw == null) {
                entry.failed = true;
                entry.failedFrame = frame;
            } else {
                entry.mesh = RemixMeshStore.get().create(raw);
            }
        } catch (RuntimeException e) {
            entry.failed = true;
            entry.failedFrame = frame;
            if (meshFailureLogCount < 8) {
                meshFailureLogCount++;
                LOGGER.warn("[flywheel] Failed to build Remix mesh from Flywheel mesh: {}", e.toString());
            }
        }
        return entry.failed ? null : entry.mesh;
    }

    private FlywheelInstanceDecoder resolveDecoder(InstanceType<?> type) {
        Object key = type;
        DecoderEntry entry = decoders.get(key);
        if (entry != null) {
            entry.lastSeenFrame = frame;
            if (!entry.failed) return entry.decoder;
            if (frame - entry.failedFrame < RETRY_FRAMES) return null;
        } else {
            entry = new DecoderEntry();
            entry.lastSeenFrame = frame;
            decoders.put(key, entry);
        }
        FlywheelInstanceDecoder decoder = FlywheelInstanceDecoder.tryCreate(type);
        if (decoder == null) {
            entry.decoder = null;
            entry.failed = true;
            entry.failedFrame = frame;
            if (decoderFailureLogCount < 8) {
                decoderFailureLogCount++;
                LOGGER.warn("[flywheel] Unsupported Flywheel instance type {} skipped by the Remix bridge",
                        type == null ? "null" : type.vertexShader());
            }
            return null;
        }
        entry.decoder = decoder;
        entry.failed = false;
        return decoder;
    }

    // ------------------------------------------------------------------
    // Scene lifecycle
    // ------------------------------------------------------------------

    /** Hides every retained instance once, until submission resumes. */
    private void hideAllOnce(RemixAPI api) {
        if (sceneHidden || drawStates.isEmpty()) return;
        try {
            for (DrawState state : drawStates.values()) {
                for (Slot slot : state.slots.values()) {
                    if (!slot.instance.isDeletedFast()) slot.instance.hideFromScene(api);
                }
            }
            sceneHidden = true;
        } catch (RuntimeException e) {
            // Leave sceneHidden unset so the next frame retries the hide.
            reportError("hide", e);
        }
    }

    /**
     * Evicts cache entries no live draw used this frame, destroying the Remix
     * mesh / closing the decoder they own. A mesh still referenced by a live
     * draw state or slot (e.g. its draw threw before resolving this frame) is
     * kept until that reference goes away, so eviction never destroys a mesh
     * a retained instance may still submit; such entries are bounded by the
     * live draw set. Failed entries a live draw keeps hitting stay stamped
     * and are retried after {@link #RETRY_FRAMES}.
     */
    private void sweepCaches() {
        inUseMeshes.clear();
        for (DrawState state : drawStates.values()) {
            if (state.mesh != null) inUseMeshes.put(state.mesh, Boolean.TRUE);
            for (Slot slot : state.slots.values()) {
                if (slot.mesh != null && slot.mesh != state.mesh) {
                    inUseMeshes.put(slot.mesh, Boolean.TRUE);
                }
            }
        }
        Iterator<Map.Entry<Object, IdentityHashMap<Object, MeshEntry>>> meshIt =
                meshCache.entrySet().iterator();
        while (meshIt.hasNext()) {
            IdentityHashMap<Object, MeshEntry> byMaterial = meshIt.next().getValue();
            Iterator<MeshEntry> entryIt = byMaterial.values().iterator();
            while (entryIt.hasNext()) {
                MeshEntry entry = entryIt.next();
                if (entry.lastSeenFrame == frame) continue;
                if (entry.mesh != null && inUseMeshes.containsKey(entry.mesh)) continue;
                destroyMesh(entry.mesh);
                entryIt.remove();
            }
            if (byMaterial.isEmpty()) meshIt.remove();
        }
        inUseMeshes.clear();
        materialCache.values().removeIf(entry -> entry.lastSeenFrame != frame);
        Iterator<DecoderEntry> decoderIt = decoders.values().iterator();
        while (decoderIt.hasNext()) {
            DecoderEntry entry = decoderIt.next();
            if (entry.lastSeenFrame == frame) continue;
            closeDecoder(entry.decoder);
            decoderIt.remove();
        }
    }

    private static void destroyMesh(RemixMesh mesh) {
        if (mesh == null) return;
        try {
            if (!mesh.isDeleted()) mesh.destroy();
        } catch (RuntimeException e) {
            reportError("mesh destroy", e);
        }
    }

    private static void closeDecoder(FlywheelInstanceDecoder decoder) {
        if (decoder == null) return;
        try {
            decoder.close();
        } catch (RuntimeException ignored) {
        }
    }

    private void destroySlots(DrawState state) {
        if (state.slots.isEmpty()) return;
        for (Slot slot : state.slots.values()) {
            destroySlot(slot);
        }
        state.slots.clear();
    }

    private static void destroySlot(Slot slot) {
        try {
            if (!slot.instance.isDeleted()) slot.instance.destroy();
        } catch (RuntimeException e) {
            reportError("slot destroy", e);
        }
    }

    /** Drops every cached asset; the next frame rebuilds from whatever Flywheel still draws. */
    private void reset(String reason) {
        for (DrawState state : drawStates.values()) {
            destroySlots(state);
        }
        drawStates.clear();
        for (IdentityHashMap<Object, MeshEntry> byMaterial : meshCache.values()) {
            for (MeshEntry entry : byMaterial.values()) {
                destroyMesh(entry.mesh);
            }
        }
        meshCache.clear();
        materialCache.clear();
        for (DecoderEntry entry : decoders.values()) {
            closeDecoder(entry.decoder);
        }
        decoders.clear();
        inUseMeshes.clear();
        errorLogCount = 0;
        materialFailureLogCount = 0;
        meshFailureLogCount = 0;
        decoderFailureLogCount = 0;
        guardLogMask = 0;
        summaryLogged = false;
        submitLogged = false;
        createdSlotThisFrame = false;
        sceneHidden = false;
        LOGGER.debug("[flywheel] Bridge state reset ({})", reason);
    }

    private static boolean sameMatrix(float[] a, float[] b) {
        for (int i = 0; i < 12; i++) {
            if (Float.floatToIntBits(a[i]) != Float.floatToIntBits(b[i])) return false;
        }
        return true;
    }

    private static void reportError(String what, Throwable e) {
        FlywheelBridge bridge = INSTANCE;
        bridge.errorLogCount++;
        if (bridge.errorLogCount <= 5 || (bridge.errorLogCount % 600) == 0) {
            LOGGER.warn("[flywheel] Error during {} (#{}): {}", what, bridge.errorLogCount, e.toString());
            if (bridge.errorLogCount <= 2) {
                LOGGER.warn("[flywheel] stack trace", e);
            }
        }
    }

    // ------------------------------------------------------------------
    // Small holders
    // ------------------------------------------------------------------

    private static final class MeshEntry {
        RemixMesh mesh;
        boolean failed;
        long failedFrame;
        long lastSeenFrame;
    }

    private static final class MaterialEntry {
        RemixMaterial material;
        boolean failed;
        long failedFrame;
        long lastSeenFrame;
    }

    private static final class DecoderEntry {
        FlywheelInstanceDecoder decoder;
        boolean failed;
        long failedFrame;
        long lastSeenFrame;
    }

    private static final class DrawState {
        RemixMaterial material;
        RemixMesh mesh;
        long seenFrame;
        final IdentityHashMap<Object, Slot> slots = new IdentityHashMap<>();
    }

    private static final class Slot {
        final RemixInstance instance;
        final Transform transform = new Transform();
        RemixMesh mesh;
        boolean hasMatrix;
        long seenFrame;

        Slot(RemixInstance instance, RemixMesh mesh) {
            this.instance = instance;
            this.mesh = mesh;
        }
    }
}
