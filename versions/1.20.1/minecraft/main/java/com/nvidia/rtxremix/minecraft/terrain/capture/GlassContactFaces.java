/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.terrain.capture;

import com.nvidia.rtxremix.minecraft.lightfix.LightFixState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;

/**
 * The mesh side of the light fix: glass-like blocks (clear and stained glass, tinted glass, ice, slime, honey)
 * get the faces vanilla culls against an opaque block, glass touching other glass or water is separated by a
 * hairline of air, and water and lava faces that touch glass are pulled a hair off it. All of it follows
 * {@link LightFixState#enabled}, so with the fix off the mesh is exactly the shipped one.
 *
 * <p>Why: a ray that enters a see-through block has to leave it through a face, or the runtime never closes the
 * medium and whatever the block rests on stays uncoloured; two coplanar faces on one plane are hit in an
 * arbitrary order per ray, which breaks the same medium tracking.
 */
public final class GlassContactFaces {

    /**
     * Keep the reversed (downward-facing) copy of the water top face even while the fix is on. A camera ray that
     * comes up through water, for example from inside a glass room under a lake, meets the surface from below,
     * where only the reversed copy faces it. Off by default: the fix drops the copy, because the two coplanar
     * water faces cancel each other absorption.
     */
    public static volatile boolean keepWaterUnderside = false;

    /**
     * Pull water and lava bottom and side faces that touch a glass-like block a hair off the glass, so the glass
     * back face and the fluid face are never coplanar (water over glass and lava enclosed in glass flickered).
     */
    public static volatile boolean nudgeWater = true;

    /**
     * Pull the faces of a glass-like block that touch another glass-like block (another colour of glass, water) a
     * hair into their own block, exactly as faces against opaque blocks are. Vanilla only culls the face between
     * two blocks of the same kind, so different glasses draw coplanar faces on the shared plane.
     */
    public static volatile boolean separateGlass = true;

    private GlassContactFaces() {}

    static boolean glassLike(BlockState state) {
        return glassLikeLayer(BlockQuadEmitter.classifyBlockLayer(state));
    }

    /** glassLike for a caller that already classified the block: no second render-type lookup. */
    static boolean glassLikeLayer(String layer) {
        return "glass".equals(layer) || "translucent".equals(layer);
    }

    /**
     * True when a face vanilla culled must be drawn after all: a glass-like block against an opaque full cube.
     * The neighbour position is only read.
     */
    static boolean keepsContactFace(BlockGetter world, BlockState state, BlockState neighbor, BlockPos neighborPos) {
        if (!LightFixState.enabled || state.canOcclude() || !neighbor.canOcclude()) {
            return false;
        }
        return glassLike(state) && neighbor.isSolidRender(world, neighborPos);
    }

    /** Whether the reversed copy of the water top face is dropped (it is while the fix is on). */
    static boolean dropReversedWaterTop() {
        return LightFixState.enabled && !keepWaterUnderside;
    }

    /**
     * Moves a baked quad that lies flat on a face of its block a hair into the block when the neighbour on that
     * side is an opaque full cube (a kept contact face) or, with separateGlass, another glass-like block.
     *
     * @param p four xyz vertices already offset by (lx, ly, lz)
     * @param stateLayer classifyBlockLayer(state), already computed by the emitter for every block;
     *                   judging by it here keeps the per-quad hot path free of render-type lookups and
     *                   neighbour queries for the overwhelmingly common non-glass quad
     * @param pos the block being emitted, read only
     * @param scratch a mutable position this call may use
     */
    static void lift(float[] p, float lx, float ly, float lz, BlockGetter world, BlockState state,
                     String stateLayer, BlockPos pos, BlockPos.MutableBlockPos scratch) {
        if (!LightFixState.enabled || state.canOcclude() || !glassLikeLayer(stateLayer)) {
            return;
        }
        for (int axis = 0; axis < 3; axis++) {
            float blockMin = axis == 0 ? lx : axis == 1 ? ly : lz;
            int dir = ContactFaces.faceOnAxis(p, axis, blockMin);
            if (dir == 0) {
                continue;
            }
            scratch.set(
                    pos.getX() + (axis == 0 ? dir : 0),
                    pos.getY() + (axis == 1 ? dir : 0),
                    pos.getZ() + (axis == 2 ? dir : 0));
            BlockState neighbor = world.getBlockState(scratch);
            if ((neighbor.canOcclude() && neighbor.isSolidRender(world, scratch))
                    || (separateGlass && glassLike(neighbor))) {
                ContactFaces.insetOntoBlockFace(p, axis, dir, blockMin, ContactFaces.INSET);
                return;
            }
        }
    }

    /**
     * Pulls a fluid face a hair off a glass-like neighbour, against its outward normal.
     *
     * @param neighbor the block the face touches, already read through the emitter's block-state cache
     * @param positions the four face vertices as the emitter holds them
     * @param nx outward normal, pointing at the neighbour
     */
    static void nudgeFluidFace(BlockState neighbor, float[] positions, float nx, float ny, float nz) {
        if (!LightFixState.enabled || !nudgeWater) {
            return;
        }
        if (!glassLike(neighbor)) {
            return;
        }
        for (int i = 0; i < 4; i++) {
            positions[i * 3] -= nx * ContactFaces.INSET;
            positions[i * 3 + 1] -= ny * ContactFaces.INSET;
            positions[i * 3 + 2] -= nz * ContactFaces.INSET;
        }
    }
}
