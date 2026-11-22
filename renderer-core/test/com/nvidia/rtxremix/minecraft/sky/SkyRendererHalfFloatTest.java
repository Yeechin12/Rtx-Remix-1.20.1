/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.sky;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * {@code SkyRenderer.floatToHalfBits} stands in for {@code Float.floatToFloat16} (Java 20), which a
 * Java 17 target does not have. The tests run on a newer JDK, so they can compare against the real one.
 */
class SkyRendererHalfFloatTest {
    private static final MethodHandle JDK_FLOAT_TO_HALF = lookup("floatToFloat16", float.class);
    private static final MethodHandle JDK_HALF_TO_FLOAT = lookup("float16ToFloat", short.class);

    /** Float.floatToFloat16 and float16ToFloat are Java 20; this source level is 17, so they are reached by handle. */
    private static MethodHandle lookup(String name, Class<?> argument) {
        try {
            return MethodHandles.publicLookup().unreflect(Float.class.getMethod(name, argument));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("these tests need a JDK with Float." + name + " (Java 20+)", e);
        }
    }

    private static short jdkHalfBits(float value) {
        try {
            return (short) JDK_FLOAT_TO_HALF.invokeExact(value);
        } catch (Throwable t) {
            throw new AssertionError(t);
        }
    }

    private static float jdkHalfToFloat(short bits) {
        try {
            return (float) JDK_HALF_TO_FLOAT.invokeExact(bits);
        } catch (Throwable t) {
            throw new AssertionError(t);
        }
    }

    private static void assertSame(float value) {
        assertEquals(
                jdkHalfBits(value),
                SkyRenderer.floatToHalfBits(value),
                () -> "float bits 0x" + Integer.toHexString(Float.floatToRawIntBits(value)) + " (" + value + ")");
    }

    @Test
    void matchesTheJdkOnEdgeCases() {
        float[] edges = {
            0.0f, -0.0f, 1.0f, -1.0f, 0.5f, 2.0f, 65504.0f, 65519.99f, 65520.0f, 70000.0f, -70000.0f,
            6.1035156e-5f, 5.9604645e-8f, 2.9802322e-8f, 2.98023233e-8f, 1.0e-9f, Float.MIN_VALUE, Float.MAX_VALUE,
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN, 0.1f, 0.3333333f, 3.14159265f,
        };
        for (float value : edges) {
            assertSame(value);
        }
    }

    @Test
    void matchesTheJdkOnRandomBitPatterns() {
        Random random = new Random(0x5EED);
        for (int i = 0; i < 1_000_000; i++) {
            float value = Float.intBitsToFloat(random.nextInt());
            if (Float.isNaN(value)) {
                // NaN payloads are not specified to round-trip identically; both must still be a half NaN
                short bits = SkyRenderer.floatToHalfBits(value);
                assertEquals(0x7C00, bits & 0x7C00);
                assertEquals(true, (bits & 0x3FF) != 0);
                continue;
            }
            assertSame(value);
        }
    }

    @Test
    void matchesTheJdkOnEveryHalfNeighbourhood() {
        // each representable half, and the floats just either side of it, exercise the rounding tie cases
        for (int half = 0; half < 0x10000; half++) {
            float exact = jdkHalfToFloat((short) half);
            if (Float.isNaN(exact)) {
                continue;
            }
            int bits = Float.floatToRawIntBits(exact);
            for (int delta = -3; delta <= 3; delta++) {
                assertSame(Float.intBitsToFloat(bits + delta));
            }
        }
    }
}
