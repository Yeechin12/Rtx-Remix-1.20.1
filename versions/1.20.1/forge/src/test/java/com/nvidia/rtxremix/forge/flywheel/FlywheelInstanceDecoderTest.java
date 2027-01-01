/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.forge.flywheel;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.instance.InstanceHandle;
import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.instance.InstanceWriter;
import dev.engine_room.flywheel.api.layout.FloatRepr;
import dev.engine_room.flywheel.api.layout.IntegerRepr;
import dev.engine_room.flywheel.api.layout.Layout;
import dev.engine_room.flywheel.api.layout.LayoutBuilder;
import dev.engine_room.flywheel.api.layout.VectorElementType;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the Flywheel instance decoder against layouts matching the ones
 * shipped by Flywheel 1.0.5 and Create 6.0.8. The expected transforms are
 * derived from the corresponding vertex shaders
 * ({@code create:flywheel/instance/rotating.vert} etc.).
 */
class FlywheelInstanceDecoderTest {

    // ------------------------------------------------------------------
    // Layouts mirroring Flywheel / Create registrations
    // ------------------------------------------------------------------

    private static Layout rotatingLayout() {
        return LayoutBuilder.create()
                .vector("color", FloatRepr.NORMALIZED_UNSIGNED_BYTE, 4)
                .vector("light", FloatRepr.UNSIGNED_SHORT, 2)
                .vector("overlay", IntegerRepr.SHORT, 2)
                .vector("rotation", FloatRepr.FLOAT, 4)
                .vector("pos", FloatRepr.FLOAT, 3)
                .scalar("speed", FloatRepr.FLOAT)
                .scalar("offset", FloatRepr.FLOAT)
                .vector("axis", FloatRepr.NORMALIZED_BYTE, 3)
                .build();
    }

    private static Layout orientedLayout() {
        return LayoutBuilder.create()
                .vector("color", FloatRepr.NORMALIZED_UNSIGNED_BYTE, 4)
                .vector("overlay", IntegerRepr.SHORT, 2)
                .vector("light", FloatRepr.UNSIGNED_SHORT, 2)
                .vector("position", FloatRepr.FLOAT, 3)
                .vector("pivot", FloatRepr.FLOAT, 3)
                .vector("rotation", FloatRepr.FLOAT, 4)
                .build();
    }

    private static Layout poseLayout() {
        return LayoutBuilder.create()
                .vector("color", FloatRepr.NORMALIZED_UNSIGNED_BYTE, 4)
                .vector("overlay", IntegerRepr.SHORT, 2)
                .vector("light", FloatRepr.UNSIGNED_SHORT, 2)
                .matrix("pose", FloatRepr.FLOAT, 4)
                .build();
    }

    private static Layout fluidLayout() {
        return LayoutBuilder.create()
                .matrix("pose", FloatRepr.FLOAT, 4)
                .vector("color", FloatRepr.NORMALIZED_UNSIGNED_BYTE, 4)
                .vector("light", FloatRepr.UNSIGNED_SHORT, 2)
                .vector("overlay", IntegerRepr.SHORT, 2)
                .scalar("progress", FloatRepr.FLOAT)
                .scalar("vScale", FloatRepr.FLOAT)
                .scalar("v0", FloatRepr.FLOAT)
                .build();
    }

    private static Layout scrollingLayout() {
        return LayoutBuilder.create()
                .vector("color", FloatRepr.NORMALIZED_UNSIGNED_BYTE, 4)
                .vector("light", FloatRepr.UNSIGNED_SHORT, 2)
                .vector("overlay", IntegerRepr.SHORT, 2)
                .vector("pos", FloatRepr.FLOAT, 3)
                .vector("rotation", FloatRepr.FLOAT, 4)
                .vector("speed", FloatRepr.FLOAT, 2)
                .vector("diff", FloatRepr.FLOAT, 2)
                .vector("scale", FloatRepr.FLOAT, 2)
                .vector("offset", FloatRepr.FLOAT, 2)
                .build();
    }

    private static Layout shadowLayout() {
        return LayoutBuilder.create()
                .vector("pos", FloatRepr.FLOAT, 3)
                .vector("entityPosXZ", FloatRepr.FLOAT, 2)
                .vector("size", FloatRepr.FLOAT, 2)
                .scalar("alpha", FloatRepr.FLOAT)
                .scalar("radius", FloatRepr.FLOAT)
                .build();
    }

    // ------------------------------------------------------------------
    // Test doubles
    // ------------------------------------------------------------------

    static final class TestInstance implements Instance {
        final float[] position = { 0, 0, 0 };
        final float[] pivot = { 0, 0, 0 };
        final float[] rotation = { 0, 0, 0, 1 };
        final float[] axis = { 0, 0, 1 };
        final float[] pose = {
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                0, 0, 0, 1 };
        float speed;
        float offset;
        float progress = 1.0f;

        @Override public InstanceType<?> type() { return null; }
        @Override public InstanceHandle handle() { return null; }
    }

    static final class TestType implements InstanceType<TestInstance> {
        final Layout layout;
        final InstanceWriter<TestInstance> writer;

        TestType(Layout layout) {
            this.layout = layout;
            this.writer = buildWriter(layout);
        }

        @Override public TestInstance create(InstanceHandle handle) { return new TestInstance(); }
        @Override public Layout layout() { return layout; }
        @Override public InstanceWriter<TestInstance> writer() { return writer; }
        @Override public ResourceLocation vertexShader() { return null; }
        @Override public ResourceLocation cullShader() { return null; }
    }

    private static InstanceWriter<TestInstance> buildWriter(Layout layout) {
        Map<String, Layout.Element> elements = layout.asMap();
        return (ptr, instance) -> {
            writeVector(ptr, elements.get("pos"), instance.position, false);
            writeVector(ptr, elements.get("position"), instance.position, false);
            writeVector(ptr, elements.get("pivot"), instance.pivot, false);
            writeVector(ptr, elements.get("rotation"), instance.rotation, false);
            writeVector(ptr, elements.get("axis"), instance.axis, true);
            writeScalar(ptr, elements.get("speed"), instance.speed);
            writeScalar(ptr, elements.get("offset"), instance.offset);
            writeScalar(ptr, elements.get("progress"), instance.progress);
            Layout.Element pose = elements.get("pose");
            if (pose != null) {
                // Flywheel writes Matrix4f.m00..m33 column-major (m<col><row>).
                long base = ptr + pose.byteOffset();
                for (int i = 0; i < 16; i++) {
                    MemoryUtil.memPutFloat(base + (long) i * 4, instance.pose[i]);
                }
            }
        };
    }

    private static void writeScalar(long ptr, Layout.Element element, float value) {
        if (element == null) return;
        MemoryUtil.memPutFloat(ptr + element.byteOffset(), value);
    }

    private static void writeVector(long ptr, Layout.Element element, float[] values, boolean normalizedByte) {
        if (element == null) return;
        long base = ptr + element.byteOffset();
        boolean signedShort = element.type() instanceof VectorElementType vector
                && vector.repr() == IntegerRepr.SHORT;
        for (int i = 0; i < values.length; i++) {
            if (normalizedByte) {
                MemoryUtil.memPutByte(base + i, (byte) Math.round(values[i] * 127.0f));
            } else if (signedShort) {
                MemoryUtil.memPutShort(base + (long) i * 2, (short) values[i]);
            } else {
                MemoryUtil.memPutFloat(base + (long) i * 4, values[i]);
            }
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static TestInstance quatZ90(TestInstance instance) {
        double half = Math.toRadians(90.0) * 0.5;
        instance.rotation[0] = 0f;
        instance.rotation[1] = 0f;
        instance.rotation[2] = (float) Math.sin(half);
        instance.rotation[3] = (float) Math.cos(half);
        return instance;
    }

    private static float[] transform(float[] m, float x, float y, float z) {
        return new float[] {
                m[0] * x + m[1] * y + m[2] * z + m[3],
                m[4] * x + m[5] * y + m[6] * z + m[7],
                m[8] * x + m[9] * y + m[10] * z + m[11],
        };
    }

    private static void assertPoint(float[] expected, float[] m, float x, float y, float z) {
        float[] actual = transform(m, x, y, z);
        assertEquals(expected[0], actual[0], 1.0e-4f, "x");
        assertEquals(expected[1], actual[1], 1.0e-4f, "y");
        assertEquals(expected[2], actual[2], 1.0e-4f, "z");
    }

    // ------------------------------------------------------------------
    // Tests
    // ------------------------------------------------------------------

    @Test
    void rotatingInstanceMatchesShaderMathAndAddsOrigin() {
        FlywheelInstanceDecoder decoder = FlywheelInstanceDecoder.tryCreate(new TestType(rotatingLayout()));
        assertNotNull(decoder);
        try {
            TestInstance instance = new TestInstance();
            instance.rotation[0] = 0f;
            instance.rotation[1] = 0f;
            instance.rotation[2] = 0f;
            instance.rotation[3] = 1f;
            instance.position[0] = 0f;
            instance.position[1] = 0f;
            instance.position[2] = 0f;
            instance.axis[0] = 0f;
            instance.axis[1] = 0f;
            instance.axis[2] = 1f;
            instance.speed = 90f;
            instance.offset = 0f;

            float[] out = new float[12];
            assertTrue(decoder.decode(instance, 1.0f, 10, 0, 0, out));

            // Local point (1, .5, 0): rotate 90 degrees around Z about the block center,
            // then shift into the block and by the render origin.
            assertPoint(new float[] { 10.5f, 1.0f, 0f }, out, 1f, 0.5f, 0f);
            // The block center itself stays put.
            assertPoint(new float[] { 10.5f, 0.5f, 0.5f }, out, 0.5f, 0.5f, 0.5f);
        } finally {
            decoder.close();
        }
    }

    @Test
    void rotatingInstanceSupportsXAxis() {
        FlywheelInstanceDecoder decoder = FlywheelInstanceDecoder.tryCreate(new TestType(rotatingLayout()));
        assertNotNull(decoder);
        try {
            TestInstance instance = new TestInstance();
            instance.rotation[0] = 0f;
            instance.rotation[1] = 0f;
            instance.rotation[2] = 0f;
            instance.rotation[3] = 1f;
            instance.axis[0] = 1f;
            instance.axis[1] = 0f;
            instance.axis[2] = 0f;
            instance.speed = 90f;
            instance.offset = 0f;

            float[] out = new float[12];
            assertTrue(decoder.decode(instance, 1.0f, 0, 0, 0, out));
            // R_x(90): local y -> z. Point (0.5, 1, 0.5): center-relative (0, .5, 0) -> (0, 0, .5).
            assertPoint(new float[] { 0.5f, 0.5f, 1.0f }, out, 0.5f, 1.0f, 0.5f);
        } finally {
            decoder.close();
        }
    }

    @Test
    void orientedInstanceRotatesAroundPivot() {
        FlywheelInstanceDecoder decoder = FlywheelInstanceDecoder.tryCreate(new TestType(orientedLayout()));
        assertNotNull(decoder);
        try {
            TestInstance instance = quatZ90(new TestInstance());
            instance.position[0] = 1f;
            instance.position[1] = 2f;
            instance.position[2] = 3f;
            instance.pivot[0] = 0.5f;
            instance.pivot[1] = 0.5f;
            instance.pivot[2] = 0.5f;

            float[] out = new float[12];
            assertTrue(decoder.decode(instance, 0f, 0, 0, 0, out));
            // Shader: rotate(p - pivot, q) + pivot + position.
            assertPoint(new float[] { 1.5f, 3.0f, 3.5f }, out, 1.0f, 0.5f, 0.5f);
        } finally {
            decoder.close();
        }
    }

    @Test
    void poseInstanceIsTransposedAndTranslated() {
        FlywheelInstanceDecoder decoder = FlywheelInstanceDecoder.tryCreate(new TestType(poseLayout()));
        assertNotNull(decoder);
        try {
            TestInstance instance = new TestInstance();
            // Column-major translation (5, 6, 7): memory[12..14] = 5, 6, 7.
            instance.pose[12] = 5f;
            instance.pose[13] = 6f;
            instance.pose[14] = 7f;
            float[] out = new float[12];
            assertTrue(decoder.decode(instance, 0f, 1, 1, 1, out));
            assertPoint(new float[] { 7f, 8f, 9f }, out, 1f, 1f, 1f);
        } finally {
            decoder.close();
        }
    }

    @Test
    void poseInstanceHonoursRotationColumnOrder() {
        FlywheelInstanceDecoder decoder = FlywheelInstanceDecoder.tryCreate(new TestType(poseLayout()));
        assertNotNull(decoder);
        try {
            TestInstance instance = new TestInstance();
            // Column-major 90 degree rotation around Z: col0 = (0, 1, 0, 0), col1 = (-1, 0, 0, 0).
            instance.pose[0] = 0f;
            instance.pose[1] = 1f;
            instance.pose[4] = -1f;
            instance.pose[5] = 0f;
            float[] out = new float[12];
            assertTrue(decoder.decode(instance, 0f, 0, 0, 0, out));
            assertPoint(new float[] { 0f, 1f, 0f }, out, 1f, 0f, 0f);
            assertPoint(new float[] { -1f, 0f, 0f }, out, 0f, 1f, 0f);
        } finally {
            decoder.close();
        }
    }

    @Test
    void fluidInstanceScalesLocalYByProgress() {
        FlywheelInstanceDecoder decoder = FlywheelInstanceDecoder.tryCreate(new TestType(fluidLayout()));
        assertNotNull(decoder);
        try {
            TestInstance instance = new TestInstance();
            instance.progress = 0.5f;
            float[] out = new float[12];
            assertTrue(decoder.decode(instance, 0f, 0, 0, 0, out));
            assertPoint(new float[] { 1f, 1f, 3f }, out, 1f, 2f, 3f);
        } finally {
            decoder.close();
        }
    }

    @Test
    void scrollingInstanceRotatesAboutBlockCenter() {
        FlywheelInstanceDecoder decoder = FlywheelInstanceDecoder.tryCreate(new TestType(scrollingLayout()));
        assertNotNull(decoder);
        try {
            TestInstance instance = quatZ90(new TestInstance());
            float[] out = new float[12];
            assertTrue(decoder.decode(instance, 0f, 0, 0, 0, out));
            assertPoint(new float[] { 0.5f, 1.0f, 0.5f }, out, 1.0f, 0.5f, 0.5f);
        } finally {
            decoder.close();
        }
    }

    @Test
    void shadowLayoutIsRejected() {
        assertNull(FlywheelInstanceDecoder.tryCreate(new TestType(shadowLayout())));
    }

    @Test
    void orientedLayoutWithShortPivotIsRejected() {
        Layout layout = LayoutBuilder.create()
                .vector("position", FloatRepr.FLOAT, 3)
                .vector("pivot", FloatRepr.FLOAT, 2)
                .vector("rotation", FloatRepr.FLOAT, 4)
                .build();
        assertNull(FlywheelInstanceDecoder.tryCreate(new TestType(layout)));
    }

    @Test
    void orientedLayoutWithMatrixPivotIsRejected() {
        Layout layout = LayoutBuilder.create()
                .vector("position", FloatRepr.FLOAT, 3)
                .matrix("pivot", FloatRepr.FLOAT, 4)
                .vector("rotation", FloatRepr.FLOAT, 4)
                .build();
        assertNull(FlywheelInstanceDecoder.tryCreate(new TestType(layout)));
    }

    @Test
    void orientedLayoutDecodesSignedIntegerPosition() {
        Layout layout = LayoutBuilder.create()
                .vector("position", IntegerRepr.SHORT, 3)
                .vector("pivot", FloatRepr.FLOAT, 3)
                .vector("rotation", FloatRepr.FLOAT, 4)
                .build();
        FlywheelInstanceDecoder decoder = FlywheelInstanceDecoder.tryCreate(new TestType(layout));
        assertNotNull(decoder);
        try {
            TestInstance instance = new TestInstance();
            instance.position[0] = -2f;
            instance.position[1] = 3f;
            instance.position[2] = -4f;
            float[] out = new float[12];
            assertTrue(decoder.decode(instance, 0f, 0, 0, 0, out));
            // Identity rotation about a zero pivot: translation is the signed
            // position itself, not its bits reinterpreted as float.
            assertPoint(new float[] { -2f, 3f, -4f }, out, 0f, 0f, 0f);
        } finally {
            decoder.close();
        }
    }
}
