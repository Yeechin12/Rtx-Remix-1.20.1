/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge.flywheel;

import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;
import com.nvidia.rtxremix.minecraft.asset.RemixMaterial;
import com.nvidia.rtxremix.minecraft.asset.RemixMesh;
import com.nvidia.rtxremix.minecraft.asset.RemixMeshSurface;
import com.nvidia.rtxremix.minecraft.texture.BlockTextureManager;
import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;
import dev.engine_room.flywheel.api.model.IndexSequence;
import dev.engine_room.flywheel.api.model.Mesh;
import dev.engine_room.flywheel.api.vertex.MutableVertexList;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

/**
 * Converts a Flywheel {@link Mesh} into a Remix mesh surface.
 *
 * <p>Vertices are read through Flywheel's own {@link Mesh#write(MutableVertexList)}
 * contract, so custom mesh implementations (model trees, retextured and
 * transformed meshes) are handled the same way. UVs are already in atlas space
 * because Flywheel's material texture is the block atlas; the per-vertex texcoord
 * bounds Remix asks for are recovered by locating the sprite that contains each
 * UV ({@link BlockTextureManager#spriteAtUv}).
 *
 * <p>Winding: Remix treats triangles with the opposite winding to OpenGL, so
 * every triangle from {@link Mesh#indexSequence()} has its last two indices
 * swapped (the terrain and entity paths do the same).
 */
final class FlywheelMeshBuilder {

    private static final int VERTEX_STRIDE = HardcodedVertex.STRIDE;

    private FlywheelMeshBuilder() {}

    /**
     * Builds an uncreated {@link RemixMesh} for the given Flywheel mesh and material,
     * or returns null when the mesh cannot be represented (empty, non-indexed,
     * not a triangle list, ...).
     */
    static RemixMesh build(Mesh mesh, RemixMaterial material, BlockTextureManager textures) {
        int vertexCount = mesh.vertexCount();
        int indexCount = mesh.indexCount();
        if (vertexCount <= 0 || indexCount <= 0 || (indexCount % 3) != 0) {
            return null;
        }
        IndexSequence sequence = mesh.indexSequence();
        if (sequence == null) {
            return null;
        }

        CaptureVertexList capture = new CaptureVertexList(vertexCount);
        mesh.write(capture);
        if (capture.written != vertexCount) {
            // Some meshes may declare more vertices than they write; trust what was written
            // only when it stays within the declared bounds.
            if (capture.written <= 0) return null;
        }
        int written = Math.min(capture.written, vertexCount);
        if (written < 3) return null;

        int[] indices = readIndices(sequence, indexCount);
        if (indices == null) return null;
        for (int i = 0; i < indexCount; i++) {
            if (indices[i] < 0 || indices[i] >= written) {
                return null;
            }
        }

        ByteBuffer vertices = DirectBufferPool.acquire(written * VERTEX_STRIDE);
        ByteBuffer indexBuffer = DirectBufferPool.acquire(indexCount * Integer.BYTES);
        boolean transferred = false;
        try {
            for (int i = 0; i < written; i++) {
                boolean bounded = writeVertex(vertices, capture, i, textures);
                if (!bounded) {
                    // Bounds are written as a full-atlas rect when no sprite matches.
                }
            }
            vertices.flip();

            for (int t = 0; t < indexCount; t += 3) {
                indexBuffer.putInt(indices[t]);
                indexBuffer.putInt(indices[t + 2]);
                indexBuffer.putInt(indices[t + 1]);
            }
            indexBuffer.flip();

            RemixMeshSurface surface = new RemixMeshSurface(material)
                    .setVertexData(vertices, written)
                    .setIndexData(indexBuffer, indexCount)
                    .setFlags(MeshInfoSurfaceTriangles.TEXCOORD_BOUNDS);
            transferred = true;
            return new RemixMesh(new RemixMeshSurface[] { surface });
        } finally {
            if (!transferred) {
                DirectBufferPool.release(vertices);
                DirectBufferPool.release(indexBuffer);
            }
        }
    }

    private static int[] readIndices(IndexSequence sequence, int indexCount) {
        ByteBuffer scratch = MemoryUtil.memAlloc(indexCount * Integer.BYTES);
        try {
            long address = MemoryUtil.memAddress(scratch);
            sequence.fill(address, indexCount);
            int[] indices = new int[indexCount];
            for (int i = 0; i < indexCount; i++) {
                indices[i] = MemoryUtil.memGetInt(address + (long) i * Integer.BYTES);
            }
            return indices;
        } catch (RuntimeException e) {
            return null;
        } finally {
            MemoryUtil.memFree(scratch);
        }
    }

    /** Writes one vertex into the pooled buffer; returns whether a sprite rect was found. */
    private static boolean writeVertex(ByteBuffer out, CaptureVertexList capture, int index,
                                       BlockTextureManager textures) {
        float x = capture.x[index];
        float y = capture.y[index];
        float z = capture.z[index];
        float nx = capture.normalX[index];
        float ny = capture.normalY[index];
        float nz = capture.normalZ[index];
        float normalLengthSq = nx * nx + ny * ny + nz * nz;
        if (normalLengthSq > 1.0E-12f && Float.isFinite(normalLengthSq)) {
            float inverse = 1.0f / (float) Math.sqrt(normalLengthSq);
            nx *= inverse;
            ny *= inverse;
            nz *= inverse;
        } else {
            nx = 0f;
            ny = 1f;
            nz = 0f;
        }
        float u = capture.u[index];
        float v = capture.v[index];
        int color = packArgb(capture.r[index], capture.g[index], capture.b[index], capture.a[index]);

        int boundsMin = 0;
        int boundsMax = 0;
        BlockTextureManager.SpriteEntry sprite = textures != null ? textures.spriteAtUv(u, v) : null;
        if (sprite != null) {
            boundsMin = HardcodedVertex.packHalf2x16(sprite.u0, sprite.v0);
            boundsMax = HardcodedVertex.packHalf2x16(sprite.u1, sprite.v1);
        } else {
            // Full-atlas bounds behave like "no bounds" and keep sampling inside the texture.
            boundsMin = HardcodedVertex.packHalf2x16(0f, 0f);
            boundsMax = HardcodedVertex.packHalf2x16(1f, 1f);
        }
        RemixMeshSurface.putVertex(out, x, y, z, nx, ny, nz, u, v, color, boundsMin, boundsMax);
        return sprite != null;
    }

    private static int packArgb(float r, float g, float b, float a) {
        int ri = clampByte(r);
        int gi = clampByte(g);
        int bi = clampByte(b);
        int ai = clampByte(a);
        return (ai << 24) | (ri << 16) | (gi << 8) | bi;
    }

    private static int clampByte(float value) {
        if (!(value > 0f)) return 0;      // also maps NaN to 0
        if (value >= 1f) return 255;
        return Math.round(value * 255.0f);
    }

    /** Captures a Flywheel vertex stream into flat arrays. */
    private static final class CaptureVertexList implements MutableVertexList {
        final int capacity;
        final float[] x, y, z;
        final float[] normalX, normalY, normalZ;
        final float[] u, v;
        final float[] r, g, b, a;
        int written;

        CaptureVertexList(int capacity) {
            this.capacity = capacity;
            x = new float[capacity];
            y = new float[capacity];
            z = new float[capacity];
            normalX = new float[capacity];
            normalY = new float[capacity];
            normalZ = new float[capacity];
            u = new float[capacity];
            v = new float[capacity];
            r = new float[capacity];
            g = new float[capacity];
            b = new float[capacity];
            a = new float[capacity];
        }

        private void mark(int index) {
            if (index >= 0 && index + 1 > written) {
                written = index + 1;
            }
        }

        @Override public int vertexCount() { return capacity; }
        @Override public float x(int i) { return x[i]; }
        @Override public float y(int i) { return y[i]; }
        @Override public float z(int i) { return z[i]; }
        @Override public float r(int i) { return r[i]; }
        @Override public float g(int i) { return g[i]; }
        @Override public float b(int i) { return b[i]; }
        @Override public float a(int i) { return a[i]; }
        @Override public float u(int i) { return u[i]; }
        @Override public float v(int i) { return v[i]; }
        @Override public int overlay(int i) { return 0; }
        @Override public int light(int i) { return 0; }
        @Override public float normalX(int i) { return normalX[i]; }
        @Override public float normalY(int i) { return normalY[i]; }
        @Override public float normalZ(int i) { return normalZ[i]; }

        @Override public void x(int i, float value) { x[i] = value; mark(i); }
        @Override public void y(int i, float value) { y[i] = value; mark(i); }
        @Override public void z(int i, float value) { z[i] = value; mark(i); }
        @Override public void r(int i, float value) { r[i] = value; mark(i); }
        @Override public void g(int i, float value) { g[i] = value; mark(i); }
        @Override public void b(int i, float value) { b[i] = value; mark(i); }
        @Override public void a(int i, float value) { a[i] = value; mark(i); }
        @Override public void u(int i, float value) { u[i] = value; mark(i); }
        @Override public void v(int i, float value) { v[i] = value; mark(i); }
        @Override public void overlay(int i, int value) { mark(i); }
        @Override public void light(int i, int value) { mark(i); }
        @Override public void normalX(int i, float value) { normalX[i] = value; mark(i); }
        @Override public void normalY(int i, float value) { normalY[i] = value; mark(i); }
        @Override public void normalZ(int i, float value) { normalZ[i] = value; mark(i); }
    }
}
