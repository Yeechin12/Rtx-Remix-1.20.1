/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.asset;

import com.nvidia.rtxremix.minecraft.util.DirectBufferPool;
import com.nvidia.rtxremix.HardcodedVertex;
import com.nvidia.rtxremix.MeshInfoSurfaceTriangles;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Intermediary data container for a single mesh surface. Mirrors what the
 * Remix C API expects in {@link MeshInfoSurfaceTriangles} but uses type-safe
 * {@link RemixMaterial} references instead of raw handle longs.
 *
 * <p>Not an "asset": this is consumed by {@link RemixMesh} during creation
 * and has no native lifecycle of its own. Supports two vertex data paths:
 * raw {@link ByteBuffer} (terrain) or structured {@link HardcodedVertex}
 * arrays (entities).
 */
public class RemixMeshSurface {

    private final RemixMaterial material;

    private ByteBuffer vertexData;
    private int vertexCount;
    private ByteBuffer indexData;
    private int indexCount;
    private int flags;

    private HardcodedVertex[] structuredVertices;
    private int structuredVertexCount;
    private int[] structuredIndices;
    private int structuredIndexCount;

    private final List<ByteBuffer> extraNativeBuffers = new ArrayList<>();
    /** Buffers built by the last {@link #toNative()} from the structured arrays. */
    private ByteBuffer convertedVertexBuffer;
    private ByteBuffer convertedIndexBuffer;

    public RemixMeshSurface(RemixMaterial material) {
        this.material = material;
    }

    /**
     * Raw memory path (terrain): sets pre-built native vertex buffer. The surface
     * takes ownership; replacing a buffer releases the previous pooled one.
     */
    public synchronized RemixMeshSurface setVertexData(ByteBuffer buf, int count) {
        checkCount(count, "vertex");
        if (vertexData != null && vertexData != buf) {
            DirectBufferPool.release(vertexData);
        }
        this.vertexData = buf;
        this.vertexCount = count;
        return this;
    }

    /** Raw memory path (terrain): sets pre-built native index buffer; see {@link #setVertexData}. */
    public synchronized RemixMeshSurface setIndexData(ByteBuffer buf, int count) {
        checkCount(count, "index");
        if (indexData != null && indexData != buf) {
            DirectBufferPool.release(indexData);
        }
        this.indexData = buf;
        this.indexCount = count;
        return this;
    }

    private static void checkCount(int count, String what) {
        if (count < 0) {
            throw new IllegalArgumentException(what + " count must not be negative: " + count);
        }
    }

    /** Sets the {@link MeshInfoSurfaceTriangles} flag bits for this surface. */
    public RemixMeshSurface setFlags(int flags) {
        this.flags = flags;
        return this;
    }

    /** Structured path (entities): sets HardcodedVertex array. */
    public RemixMeshSurface setVertices(HardcodedVertex[] vertices) {
        return setVertices(vertices, vertices == null ? 0 : vertices.length);
    }

    /** Structured path with a valid prefix of a reusable vertex array. */
    public synchronized RemixMeshSurface setVertices(HardcodedVertex[] vertices, int count) {
        if (vertices == null) throw new NullPointerException("vertices");
        if (count < 0 || count > vertices.length) {
            throw new IllegalArgumentException("vertex count " + count
                    + " outside array of length " + vertices.length);
        }
        this.structuredVertices = vertices;
        this.structuredVertexCount = count;
        return this;
    }

    /** Structured path (entities): sets index array. */
    public RemixMeshSurface setIndices(int[] indices) {
        return setIndices(indices, indices == null ? 0 : indices.length);
    }

    /** Structured path with a valid prefix of a reusable index array. */
    public synchronized RemixMeshSurface setIndices(int[] indices, int count) {
        if (indices == null) throw new NullPointerException("indices");
        if (count < 0 || count > indices.length) {
            throw new IllegalArgumentException("index count " + count
                    + " outside array of length " + indices.length);
        }
        this.structuredIndices = indices;
        this.structuredIndexCount = count;
        return this;
    }

    /**
     * Writes one vertex in {@link HardcodedVertex}'s native layout at the buffer's position,
     * for callers that build a surface straight into a pooled buffer instead of staging a
     * {@code HardcodedVertex} per vertex. Field order and padding match {@code writeTo}.
     */
    public static void putVertex(ByteBuffer buf,
                                 float px, float py, float pz,
                                 float nx, float ny, float nz,
                                 float u, float v,
                                 int color, int texcoordBoundsMin, int texcoordBoundsMax) {
        buf.putFloat(px).putFloat(py).putFloat(pz);
        buf.putFloat(nx).putFloat(ny).putFloat(nz);
        buf.putFloat(u).putFloat(v);
        buf.putInt(color);
        buf.putInt(texcoordBoundsMin);
        buf.putInt(texcoordBoundsMax);
        buf.putInt(0).putInt(0).putInt(0).putInt(0).putInt(0);
    }

    /** Builds the index buffer for {@code count} indices from a reusable array; the surface owns the buffer. */
    public synchronized RemixMeshSurface setIndexDataFrom(int[] indices, int count) {
        if (indices == null) throw new NullPointerException("indices");
        if (count < 0 || count > indices.length) {
            throw new IllegalArgumentException("index count " + count
                    + " outside array of length " + indices.length);
        }
        ByteBuffer iBuf = DirectBufferPool.acquire(Math.multiplyExact(count, Integer.BYTES));
        try {
            for (int i = 0; i < count; i++) {
                iBuf.putInt(indices[i]);
            }
        } catch (RuntimeException e) {
            DirectBufferPool.release(iBuf);
            throw e;
        }
        iBuf.flip();
        if (indexData != null && indexData != iBuf) {
            DirectBufferPool.release(indexData);
        }
        this.indexData = iBuf;
        this.indexCount = count;
        return this;
    }

    /** Tracks additional ByteBuffer allocations for lifecycle management. */
    public synchronized RemixMeshSurface addNativeBuffer(ByteBuffer buf) {
        extraNativeBuffers.add(buf);
        return this;
    }

    public RemixMaterial getMaterial() { return material; }

    /**
     * Converts to the JNI bridge structure for mesh creation. Package-private.
     * Idempotent in ownership: converting again (a create retry after a failure)
     * releases the buffers the previous conversion built instead of appending
     * another set to be released twice. The structured arrays are re-read each
     * time, so in-place edits between conversions are picked up.
     */
    synchronized MeshInfoSurfaceTriangles toNative() {
        // A deleted or never-created material reports handle 0.
        long materialHandle = material == null ? 0 : material.getHandle();
        if (materialHandle <= 0) {
            throw new IllegalStateException("Cannot create mesh surface without a live material");
        }
        MeshInfoSurfaceTriangles surf = new MeshInfoSurfaceTriangles();

        if (structuredVertices != null) {
            checkCount(structuredVertexCount, "vertex");
            if (structuredVertexCount > structuredVertices.length) {
                throw new IllegalArgumentException("vertex count " + structuredVertexCount
                        + " outside array of length " + structuredVertices.length);
            }
            ByteBuffer vBuf = DirectBufferPool.acquire(
                    Math.multiplyExact(structuredVertexCount, HardcodedVertex.STRIDE));
            try {
                for (int i = 0; i < structuredVertexCount; i++) {
                    structuredVertices[i].writeTo(vBuf);
                }
            } catch (RuntimeException e) {
                DirectBufferPool.release(vBuf);
                throw e;
            }
            vBuf.flip();
            replaceConvertedVertexBuffer(vBuf);
            surf.vertexBuffer = vBuf;
            surf.vertexCount = structuredVertexCount;
        } else if (vertexData != null) {
            checkCount(vertexCount, "vertex");
            surf.vertexBuffer = vertexData;
            surf.vertexCount = vertexCount;
        }

        if (structuredIndices != null) {
            checkCount(structuredIndexCount, "index");
            if (structuredIndexCount > structuredIndices.length) {
                throw new IllegalArgumentException("index count " + structuredIndexCount
                        + " outside array of length " + structuredIndices.length);
            }
            ByteBuffer iBuf = DirectBufferPool.acquire(
                    Math.multiplyExact(structuredIndexCount, Integer.BYTES));
            try {
                for (int i = 0; i < structuredIndexCount; i++) {
                    iBuf.putInt(structuredIndices[i]);
                }
            } catch (RuntimeException e) {
                DirectBufferPool.release(iBuf);
                throw e;
            }
            iBuf.flip();
            replaceConvertedIndexBuffer(iBuf);
            surf.indexBuffer = iBuf;
            surf.indexCount = structuredIndexCount;
        } else if (indexData != null) {
            checkCount(indexCount, "index");
            surf.indexBuffer = indexData;
            surf.indexCount = indexCount;
        }

        surf.material = materialHandle;
        surf.flags = flags;
        return surf;
    }

    private void replaceConvertedVertexBuffer(ByteBuffer buf) {
        if (convertedVertexBuffer != null && convertedVertexBuffer != buf) {
            extraNativeBuffers.remove(convertedVertexBuffer);
            DirectBufferPool.release(convertedVertexBuffer);
        }
        convertedVertexBuffer = buf;
        if (!extraNativeBuffers.contains(buf)) extraNativeBuffers.add(buf);
    }

    private void replaceConvertedIndexBuffer(ByteBuffer buf) {
        if (convertedIndexBuffer != null && convertedIndexBuffer != buf) {
            extraNativeBuffers.remove(convertedIndexBuffer);
            DirectBufferPool.release(convertedIndexBuffer);
        }
        convertedIndexBuffer = buf;
        if (!extraNativeBuffers.contains(buf)) extraNativeBuffers.add(buf);
    }

    /** Collects all native ByteBuffer objects for lifecycle management by RemixMesh. */
    synchronized List<ByteBuffer> collectNativeBuffers() {
        List<ByteBuffer> buffers = new ArrayList<>();
        if (vertexData != null) buffers.add(vertexData);
        if (indexData != null) buffers.add(indexData);
        buffers.addAll(extraNativeBuffers);
        return buffers;
    }

    synchronized long estimatedNativeBytes() {
        long bytes = structuredVertices != null
                ? (long) structuredVertexCount * HardcodedVertex.STRIDE
                : (long) vertexCount * HardcodedVertex.STRIDE;
        bytes += structuredIndices != null
                ? (long) structuredIndexCount * Integer.BYTES
                : (long) indexCount * Integer.BYTES;
        return bytes;
    }

    /** Releases all data references, returning pooled direct buffers. Idempotent. */
    public synchronized void disposeData() {
        DirectBufferPool.release(vertexData);
        DirectBufferPool.release(indexData);
        for (ByteBuffer b : extraNativeBuffers) DirectBufferPool.release(b);
        vertexData = null;
        indexData = null;
        convertedVertexBuffer = null;
        convertedIndexBuffer = null;
        structuredVertices = null;
        structuredVertexCount = 0;
        structuredIndices = null;
        structuredIndexCount = 0;
        extraNativeBuffers.clear();
    }
}
