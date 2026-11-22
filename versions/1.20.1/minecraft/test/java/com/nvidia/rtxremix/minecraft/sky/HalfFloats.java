/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.sky;

/** Test-side IEEE binary16 decoding; the JDK methods are Java 20+, above the supported minimum. */
final class HalfFloats {
    private HalfFloats() {
    }

    static float toFloat(short bits) {
        int sign = (bits >>> 15) & 1;
        int exponent = (bits >>> 10) & 0x1F;
        int mantissa = bits & 0x3FF;
        float value;
        if (exponent == 0) {
            value = (float) (mantissa * Math.pow(2, -24));
        } else if (exponent == 0x1F) {
            value = mantissa == 0 ? Float.POSITIVE_INFINITY : Float.NaN;
        } else {
            value = (float) ((1 + mantissa / 1024.0) * Math.pow(2, exponent - 15));
        }
        return sign == 1 ? -value : value;
    }
}
