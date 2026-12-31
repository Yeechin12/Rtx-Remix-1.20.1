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
import java.util.LinkedHashMap;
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

    /** Called at the head of {@code EngineImpl.render(RenderContext)}. */
    public static void onEngineRender(EngineImpl engine, RenderContext context) {
        if (!engineHookLogged) {
            engineHookLogged = true;
            LOGGER.info("[flywheel] EngineImpl.render hook is live (origin={}, partialTick={})",
                    engine == null ? "null" : engine.renderOrigin(),
                    context == null ? "null" : context.partialTick());
        }
        frameContext = context;
        if (engine == null || context == null) return;
        try {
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
        } catch (RuntimeException e) {
            reportError("frame capture", e);
        }
    }

    /** Called at the head of {@code EngineImpl.delete()}. */
    public static void onEngineDelete(EngineImpl engine) {
        frameContext = null;
        INSTANCE.reset("engine deleted");
    }

    /** Called at the head of {@code InstancedDrawManager.render(LightStorage, EnvironmentStorage)}. */
    public static void onDrawManagerRender(InstancedDrawManager manager, List<InstancedDraw> activeDraws) {
        if (!drawHookLogged) {
            drawHookLogged = true;
            LOGGER.info("[flywheel] InstancedDrawManager.render hook is live ({} draws registered)",
                    activeDraws == null ? -1 : activeDraws.size());
        }
        if (activeDraws == null) return;
        INSTANCE.submit(activeDraws);
    }

    /** Called at the head of {@code InstancedDrawManager.delete()}. */
    public static void onDrawManagerDelete(InstancedDrawManager manager) {
        INSTANCE.reset("draw manager deleted");
    }

    // ------------------------------------------------------------------
    // Per-frame submission
    // ------------------------------------------------------------------

    private Object activeLevel;
    private int lastAtlasRevision = -1;
    private long frame;

    private final IdentityHashMap<InstancedDraw, DrawState> drawStates = new IdentityHashMap<>();
    /** Flywheel Mesh -> (Flywheel Material -> entry); both keyed by identity. */
    private final IdentityHashMap<Object, IdentityHashMap<Object, MeshEntry>> meshCache = new IdentityHashMap<>();
    /** Flywheel Material -> atlas RemixMaterial (owned by BlockTextureManager, not by us). */
    private final IdentityHashMap<Object, RemixMaterial> materialCache = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Boolean> failedMaterials = new IdentityHashMap<>();
    private final IdentityHashMap<Object, FlywheelInstanceDecoder> decoders = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Boolean> failedDecoders = new IdentityHashMap<>();
    private final float[] decodeOut = new float[12];

    private int errorLogCount;
    private int materialFailureLogCount;
    private int meshFailureLogCount;
    private boolean summaryLogged;
    private boolean submitLogged;
    private boolean createdSlotThisFrame;

    private int guardLogMask;

    private void logGuardOnce(int bit, String message) {
        if ((guardLogMask & bit) != 0) return;
        guardLogMask |= bit;
        LOGGER.info("[flywheel] Bridge guard: {}", message);
    }

    private void submit(List<InstancedDraw> activeDraws) {
        RemixRenderer renderer = MinecraftRuntime.renderer();
        if (renderer == null || !renderer.isInitialized()) {
            logGuardOnce(1, "waiting for Remix renderer init");
            return;
        }
        RemixAPI api = renderer.getRemixApi();
        if (api == null) {
            logGuardOnce(2, "Remix API not available yet");
            return;
        }
        if (!MinecraftRuntime.isRtxEnabled() || !MinecraftRuntime.isWorldEnabled()) {
            logGuardOnce(4, "RTX capture or world capture disabled, hiding mirrored instances");
            hideAll(api);
            return;
        }
        RenderContext context = frameContext;
        if (context == null) {
            logGuardOnce(8, "no frame context yet (engine render hook not seen)");
            return;
        }
        Object level = context.level();
        if (level == null) {
            logGuardOnce(16, "render context has no level");
            return;
        }
        BlockTextureManager textures = BlockTextureManager.get();
        if (textures == null || !textures.isInitialized()) {
            logGuardOnce(32, "block texture manager not initialized yet");
            return;
        }
        if (RemixMeshStore.get() == null || RemixInstanceStore.get() == null) {
            logGuardOnce(64, "Remix mesh/instance stores not ready yet");
            return;
        }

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
        Material material = draw.material();
        if (state.materialSource != material) {
            state.materialSource = material;
            state.material = material == null ? null : resolveMaterial(material, textures);
            state.materialFailed = material != null && state.material == null;
            state.meshSource = null;
            state.mesh = null;
            state.meshFailed = false;
        }
        if (state.material == null) {
            destroySlots(state);
            return;
        }
        MeshPool.PooledMesh pooled = draw.mesh();
        if (pooled == null || pooled.isInvalid()) {
            destroySlots(state);
            return;
        }
        Object flywheelMesh = ((FlywheelPooledMeshAccessor) pooled).rtxremix$mesh();
        if (state.meshSource != flywheelMesh) {
            state.meshSource = flywheelMesh;
            state.mesh = null;
            state.meshFailed = false;
            if (flywheelMesh != null) {
                state.mesh = resolveMesh(flywheelMesh, material, state.material, textures);
                state.meshFailed = state.mesh == null;
            }
        }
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
            if (!decoder.decode(instance, renderSeconds, originX, originY, originZ, out)) continue;
            if (!slot.hasMatrix || !sameMatrix(slot.lastMatrix, out)) {
                System.arraycopy(out, 0, slot.lastMatrix, 0, 12);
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
        RemixMaterial cached = materialCache.get(key);
        if (cached != null) return cached;
        if (failedMaterials.containsKey(key)) return null;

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
            failedMaterials.put(key, Boolean.TRUE);
            if (materialFailureLogCount < 8) {
                materialFailureLogCount++;
                LOGGER.info("[flywheel] Skipping Flywheel material (texture={}, transparency={}, cutout={}, shaders={})",
                        material.texture(), material.transparency(), material.cutout(), material.shaders());
            }
            return null;
        }
        materialCache.put(key, result);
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
        if (entry != null) return entry.failed ? null : entry.mesh;

        entry = new MeshEntry();
        try {
            RemixMesh raw = FlywheelMeshBuilder.build(
                    (dev.engine_room.flywheel.api.model.Mesh) flywheelMesh, remixMaterial, textures);
            if (raw == null) {
                entry.failed = true;
            } else {
                entry.mesh = RemixMeshStore.get().create(raw);
            }
        } catch (RuntimeException e) {
            entry.failed = true;
            if (meshFailureLogCount < 8) {
                meshFailureLogCount++;
                LOGGER.warn("[flywheel] Failed to build Remix mesh from Flywheel mesh: {}", e.toString());
            }
        }
        byMaterial.put(material, entry);
        return entry.failed ? null : entry.mesh;
    }

    private FlywheelInstanceDecoder resolveDecoder(InstanceType<?> type) {
        Object key = type;
        FlywheelInstanceDecoder decoder = decoders.get(key);
        if (decoder != null) return decoder;
        if (failedDecoders.containsKey(key)) return null;
        decoder = FlywheelInstanceDecoder.tryCreate(type);
        if (decoder == null) {
            failedDecoders.put(key, Boolean.TRUE);
            LOGGER.warn("[flywheel] Unsupported Flywheel instance type {} skipped by the Remix bridge",
                    type == null ? "null" : type.vertexShader());
            return null;
        }
        decoders.put(key, decoder);
        return decoder;
    }

    // ------------------------------------------------------------------
    // Scene lifecycle
    // ------------------------------------------------------------------

    /** Hides every retained instance while Remix or world capture is disabled. */
    private void hideAll(RemixAPI api) {
        if (drawStates.isEmpty()) return;
        try {
            for (DrawState state : drawStates.values()) {
                for (Slot slot : state.slots.values()) {
                    slot.instance.hideFromScene(api);
                }
            }
        } catch (RuntimeException e) {
            reportError("hide", e);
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
                if (entry.mesh != null) {
                    try {
                        if (!entry.mesh.isDeleted()) entry.mesh.destroy();
                    } catch (RuntimeException e) {
                        reportError("mesh destroy", e);
                    }
                }
            }
        }
        meshCache.clear();
        materialCache.clear();
        failedMaterials.clear();
        for (FlywheelInstanceDecoder decoder : decoders.values()) {
            try {
                decoder.close();
            } catch (RuntimeException ignored) {
            }
        }
        decoders.clear();
        failedDecoders.clear();
        errorLogCount = 0;
        materialFailureLogCount = 0;
        meshFailureLogCount = 0;
        guardLogMask = 0;
        summaryLogged = false;
        submitLogged = false;
        createdSlotThisFrame = false;
        LOGGER.debug("[flywheel] Bridge state reset ({})", reason);
    }

    private static boolean sameMatrix(float[] a, float[] b) {
        for (int i = 0; i < 12; i++) {
            if (Float.floatToIntBits(a[i]) != Float.floatToIntBits(b[i])) return false;
        }
        return true;
    }

    private static void reportError(String what, RuntimeException e) {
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
    }

    private static final class DrawState {
        Object materialSource;
        RemixMaterial material;
        boolean materialFailed;
        Object meshSource;
        RemixMesh mesh;
        boolean meshFailed;
        long seenFrame;
        final LinkedHashMap<Object, Slot> slots = new LinkedHashMap<>();
    }

    private static final class Slot {
        final RemixInstance instance;
        final Transform transform = new Transform();
        final float[] lastMatrix = new float[12];
        RemixMesh mesh;
        boolean hasMatrix;
        long seenFrame;

        Slot(RemixInstance instance, RemixMesh mesh) {
            this.instance = instance;
            this.mesh = mesh;
        }
    }
}
