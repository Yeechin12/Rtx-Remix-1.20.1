/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge.flywheel;

import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.instance.InstanceWriter;
import dev.engine_room.flywheel.api.layout.ElementType;
import dev.engine_room.flywheel.api.layout.FloatRepr;
import dev.engine_room.flywheel.api.layout.IntegerRepr;
import dev.engine_room.flywheel.api.layout.Layout;
import dev.engine_room.flywheel.api.layout.MatrixElementType;
import dev.engine_room.flywheel.api.layout.ScalarElementType;
import dev.engine_room.flywheel.api.layout.UnsignedIntegerRepr;
import dev.engine_room.flywheel.api.layout.ValueRepr;
import dev.engine_room.flywheel.api.layout.VectorElementType;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.lwjgl.system.MemoryUtil;

import java.util.Map;

/**
 * Translates one Flywheel instance into the 3x4 affine transform a Remix scene
 * instance needs.
 *
 * <p>The instance is serialized with Flywheel's own {@link InstanceWriter} into
 * a small off-heap scratch buffer and then decoded by the element names and
 * value representations of the instance type's {@link Layout}. The transform
 * math mirrors the corresponding Flywheel vertex shaders
 * ({@code flywheel:instance/*.vert} and Create's {@code create:flywheel/instance/*.vert}):
 *
 * <ul>
 *   <li>POSE / SCROLLING_TRANSFORMED: {@code pose}</li>
 *   <li>FLUID: {@code pose} with the local Y axis scaled by {@code progress}</li>
 *   <li>ORIENTED: {@code T(position) * T(pivot) * R(rotation) * T(-pivot)}</li>
 *   <li>ROTATING (Create): {@code T(pos + .5) * R(axis, offset + t * speed) * R(rotation) * T(-.5)}</li>
 *   <li>SCROLLING (Create): {@code T(pos + .5) * R(rotation) * T(-.5)}; UV scroll is not animated</li>
 * </ul>
 *
 * Output is row-major 3x4 ({@code out[row * 4 + col]}), already translated by the
 * engine's render origin so it is in world space.
 */
final class FlywheelInstanceDecoder {

    private enum Kind { POSE, FLUID, ORIENTED, ROTATING, SCROLLING }

    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);

    private final Kind kind;
    @SuppressWarnings("rawtypes")
    private final InstanceWriter writer;
    private final long scratch;
    private final int poseOffset;
    private final Element position;
    private final Element pivot;
    private final Element rotation;
    private final Element axis;
    private final Element speed;
    private final Element offset;
    private final Element progress;
    private final Matrix4f matrix = new Matrix4f();
    private final Quaternionf quaternion = new Quaternionf();
    private final Quaternionf kinetic = new Quaternionf();

    private FlywheelInstanceDecoder(Kind kind,
                                    InstanceWriter writer,
                                    long scratch,
                                    int poseOffset,
                                    Element position,
                                    Element pivot,
                                    Element rotation,
                                    Element axis,
                                    Element speed,
                                    Element offset,
                                    Element progress) {
        this.kind = kind;
        this.writer = writer;
        this.scratch = scratch;
        this.poseOffset = poseOffset;
        this.position = position;
        this.pivot = pivot;
        this.rotation = rotation;
        this.axis = axis;
        this.speed = speed;
        this.offset = offset;
        this.progress = progress;
    }

    /**
     * Builds a decoder for the instance type, or returns null when the layout is
     * not one of the shapes above (shadows, glint, future custom types, ...).
     */
    @SuppressWarnings("rawtypes")
    static FlywheelInstanceDecoder tryCreate(InstanceType<?> type) {
        if (type == null) return null;
        Layout layout;
        try {
            layout = type.layout();
        } catch (RuntimeException e) {
            return null;
        }
        if (layout == null) return null;
        Map<String, Layout.Element> elements = layout.asMap();
        Layout.Element pose = elements.get("pose");
        Layout.Element position = elements.get("pos");
        if (position == null) position = elements.get("position");
        Layout.Element pivot = elements.get("pivot");
        Layout.Element rotation = elements.get("rotation");
        Layout.Element axis = elements.get("axis");
        Layout.Element speed = elements.get("speed");
        Layout.Element offset = elements.get("offset");
        Layout.Element progress = elements.get("progress");

        Kind kind;
        int poseOffset = -1;
        if (pose != null) {
            ElementType poseType = pose.type();
            if (!(poseType instanceof MatrixElementType matrixType)
                    || matrixType.repr() != FloatRepr.FLOAT
                    || matrixType.rows() != 4 || matrixType.columns() != 4) {
                return null;
            }
            poseOffset = pose.byteOffset();
            kind = progress != null ? Kind.FLUID : Kind.POSE;
        } else if (rotation != null && position != null) {
            if (pivot != null) {
                kind = Kind.ORIENTED;
            } else if (axis != null && speed != null && offset != null) {
                kind = Kind.ROTATING;
            } else if (elements.containsKey("diff") || elements.containsKey("scale")) {
                kind = Kind.SCROLLING;
            } else {
                return null;
            }
        } else {
            return null;
        }

        Element positionElement = Element.of(position);
        Element pivotElement = pivot == null ? null : Element.of(pivot);
        Element rotationElement = Element.of(rotation);
        Element axisElement = axis == null ? null : Element.of(axis);
        Element speedElement = speed == null ? null : Element.of(speed);
        Element offsetElement = offset == null ? null : Element.of(offset);
        Element progressElement = progress == null ? null : Element.of(progress);

        switch (kind) {
            case ORIENTED -> {
                if (positionElement == null || positionElement.components < 3
                        || pivotElement == null || pivotElement.components < 3
                        || rotationElement == null || rotationElement.components < 4) {
                    return null;
                }
            }
            case ROTATING -> {
                if (positionElement == null || positionElement.components < 3
                        || rotationElement == null || rotationElement.components < 4
                        || axisElement == null || axisElement.components < 3
                        || speedElement == null || !speedElement.scalar
                        || offsetElement == null || !offsetElement.scalar) {
                    return null;
                }
            }
            case SCROLLING -> {
                if (positionElement == null || positionElement.components < 3
                        || rotationElement == null || rotationElement.components < 4) {
                    return null;
                }
            }
            case FLUID -> {
                if (progressElement == null || !progressElement.scalar) {
                    return null;
                }
            }
            default -> {
            }
        }

        long scratch;
        try {
            scratch = MemoryUtil.nmemAlloc(Math.max(64, layout.byteSize()));
        } catch (RuntimeException e) {
            return null;
        }
        InstanceWriter writer = type.writer();
        return new FlywheelInstanceDecoder(kind, writer, scratch, poseOffset,
                positionElement, pivotElement, rotationElement, axisElement,
                speedElement, offsetElement, progressElement);
    }

    /**
     * Serializes {@code instance} and writes its world-space transform into {@code out}
     * (row-major 3x4). Returns false when the instance could not be decoded.
     */
    boolean decode(Object instance, float renderSeconds,
                   float originX, float originY, float originZ, float[] out) {
        try {
            writer.write(scratch, (dev.engine_room.flywheel.api.instance.Instance) instance);
            switch (kind) {
                case POSE -> {
                    copyPose(out, originX, originY, originZ);
                    return true;
                }
                case FLUID -> {
                    copyPose(out, originX, originY, originZ);
                    float scale = progress.read(scratch, 0);
                    if (scale != 1.0f && Float.isFinite(scale)) {
                        // Local Y scale: multiply the second linear column.
                        out[1] *= scale;
                        out[5] *= scale;
                        out[9] *= scale;
                    }
                    return true;
                }
                case ORIENTED -> {
                    float px = position.read(scratch, 0) + originX;
                    float py = position.read(scratch, 1) + originY;
                    float pz = position.read(scratch, 2) + originZ;
                    float cx = pivot != null ? pivot.read(scratch, 0) : 0f;
                    float cy = pivot != null ? pivot.read(scratch, 1) : 0f;
                    float cz = pivot != null ? pivot.read(scratch, 2) : 0f;
                    readRotation();
                    matrix.identity()
                            .translation(px, py, pz)
                            .translate(cx, cy, cz)
                            .rotate(quaternion)
                            .translate(-cx, -cy, -cz);
                    copyMatrix(out);
                    return true;
                }
                case ROTATING -> {
                    float px = position.read(scratch, 0) + originX + 0.5f;
                    float py = position.read(scratch, 1) + originY + 0.5f;
                    float pz = position.read(scratch, 2) + originZ + 0.5f;
                    readRotation();
                    float angularSpeed = this.speed.read(scratch, 0);
                    float offsetAngle = this.offset.read(scratch, 0);
                    float ax = axis.read(scratch, 0);
                    float ay = axis.read(scratch, 1);
                    float az = axis.read(scratch, 2);
                    float axisLengthSq = ax * ax + ay * ay + az * az;
                    if (axisLengthSq > 1.0E-12f && Float.isFinite(axisLengthSq)) {
                        float inverseLength = 1.0f / (float) Math.sqrt(axisLengthSq);
                        float angle = (offsetAngle + renderSeconds * angularSpeed) * DEG_TO_RAD;
                        kinetic.fromAxisAngleRad(ax * inverseLength, ay * inverseLength,
                                az * inverseLength, angle);
                    } else {
                        kinetic.identity();
                    }
                    matrix.identity()
                            .translation(px, py, pz)
                            .rotate(kinetic)
                            .rotate(quaternion)
                            .translate(-0.5f, -0.5f, -0.5f);
                    copyMatrix(out);
                    return true;
                }
                case SCROLLING -> {
                    float px = position.read(scratch, 0) + originX + 0.5f;
                    float py = position.read(scratch, 1) + originY + 0.5f;
                    float pz = position.read(scratch, 2) + originZ + 0.5f;
                    readRotation();
                    matrix.identity()
                            .translation(px, py, pz)
                            .rotate(quaternion)
                            .translate(-0.5f, -0.5f, -0.5f);
                    copyMatrix(out);
                    return true;
                }
                default -> {
                    return false;
                }
            }
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Frees the off-heap scratch buffer. */
    void close() {
        MemoryUtil.nmemFree(scratch);
    }

    private void readRotation() {
        float x = rotation.read(scratch, 0);
        float y = rotation.read(scratch, 1);
        float z = rotation.read(scratch, 2);
        float w = rotation.read(scratch, 3);
        quaternion.set(x, y, z, w);
        float lengthSq = x * x + y * y + z * z + w * w;
        if (lengthSq > 1.0E-12f && Float.isFinite(lengthSq)) {
            quaternion.normalize();
        } else {
            quaternion.identity();
        }
    }

    /**
     * Flywheel writes matrix elements column-major ({@code m00,m01,m02,m03,m10,...}
     * where the first index is the column), matching GLSL. Remix wants row-major 3x4.
     */
    private void copyPose(float[] out, float originX, float originY, float originZ) {
        long base = scratch + poseOffset;
        for (int col = 0; col < 3; col++) {
            for (int row = 0; row < 3; row++) {
                out[row * 4 + col] = MemoryUtil.memGetFloat(base + (col * 4 + row) * 4L);
            }
        }
        // Column 3 (memory floats 12..14, bytes 48..56) is the translation.
        out[3] = MemoryUtil.memGetFloat(base + 48L) + originX;
        out[7] = MemoryUtil.memGetFloat(base + 52L) + originY;
        out[11] = MemoryUtil.memGetFloat(base + 56L) + originZ;
    }

    /** Copies the JOML column-major matrix to row-major 3x4. */
    private void copyMatrix(float[] out) {
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 4; col++) {
                out[row * 4 + col] = matrix.get(col, row);
            }
        }
    }

    /** A named vector/scalar layout element with cached decode parameters. */
    private static final class Element {
        final int offset;
        final ValueRepr repr;
        final int components;
        final int stride;
        final boolean scalar;

        private Element(int offset, ValueRepr repr, int components, int stride, boolean scalar) {
            this.offset = offset;
            this.repr = repr;
            this.components = components;
            this.stride = stride;
            this.scalar = scalar;
        }

        static Element of(Layout.Element element) {
            if (element == null) return null;
            ElementType type = element.type();
            if (type instanceof VectorElementType vector) {
                ValueRepr repr = vector.repr();
                if (!isDecodable(repr)) return null;
                return new Element(element.byteOffset(), repr, vector.size(),
                        Math.max(1, repr.byteSize()), false);
            }
            if (type instanceof ScalarElementType scalar) {
                ValueRepr repr = scalar.repr();
                if (!isDecodable(repr)) return null;
                return new Element(element.byteOffset(), repr, 1,
                        Math.max(1, repr.byteSize()), true);
            }
            return null;
        }

        /** Only representations {@link #readRepr} actually decodes; anything else
         *  makes the element (and thus the layout) unsupported instead of being
         *  misread as float bits. */
        private static boolean isDecodable(ValueRepr repr) {
            if (repr instanceof FloatRepr || repr instanceof UnsignedIntegerRepr) return true;
            if (repr instanceof IntegerRepr) {
                int byteSize = repr.byteSize();
                return byteSize == 1 || byteSize == 2 || byteSize == 4;
            }
            return false;
        }

        float read(long base, int component) {
            return readRepr(base + offset + (long) component * stride, repr);
        }
    }

    private static float readRepr(long address, ValueRepr repr) {
        if (repr instanceof FloatRepr floatRepr) {
            return switch (floatRepr) {
                case FLOAT -> MemoryUtil.memGetFloat(address);
                case NORMALIZED_BYTE -> MemoryUtil.memGetByte(address) / 127.0f;
                case BYTE -> MemoryUtil.memGetByte(address);
                case UNSIGNED_BYTE -> MemoryUtil.memGetByte(address) & 0xFF;
                case NORMALIZED_UNSIGNED_BYTE -> (MemoryUtil.memGetByte(address) & 0xFF) / 255.0f;
                case SHORT -> MemoryUtil.memGetShort(address);
                case NORMALIZED_SHORT -> MemoryUtil.memGetShort(address) / 32767.0f;
                case UNSIGNED_SHORT -> MemoryUtil.memGetShort(address) & 0xFFFF;
                case NORMALIZED_UNSIGNED_SHORT -> (MemoryUtil.memGetShort(address) & 0xFFFF) / 65535.0f;
                case INT -> MemoryUtil.memGetInt(address);
                case NORMALIZED_INT -> MemoryUtil.memGetInt(address) / 2147483647.0f;
                case UNSIGNED_INT -> (float) (MemoryUtil.memGetInt(address) & 0xFFFFFFFFL);
                case NORMALIZED_UNSIGNED_INT ->
                        (float) ((MemoryUtil.memGetInt(address) & 0xFFFFFFFFL) / 4294967295.0);
            };
        }
        if (repr instanceof UnsignedIntegerRepr integerRepr) {
            return switch (integerRepr) {
                case UNSIGNED_BYTE -> MemoryUtil.memGetByte(address) & 0xFF;
                case UNSIGNED_SHORT -> MemoryUtil.memGetShort(address) & 0xFFFF;
                case UNSIGNED_INT -> (float) (MemoryUtil.memGetInt(address) & 0xFFFFFFFFL);
            };
        }
        if (repr instanceof IntegerRepr) {
            // Signed integer, sign-extended by the sized reads. Width comes from
            // the repr itself; Element.of rejects widths other than 1/2/4.
            return switch (repr.byteSize()) {
                case 1 -> MemoryUtil.memGetByte(address);
                case 2 -> MemoryUtil.memGetShort(address);
                case 4 -> MemoryUtil.memGetInt(address);
                default -> 0.0f;
            };
        }
        // Unreachable: Element.of rejects undecodable representations.
        return 0.0f;
    }
}
