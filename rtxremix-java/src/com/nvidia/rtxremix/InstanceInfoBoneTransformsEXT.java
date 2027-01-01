/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;

/**
 * Per-instance bone transforms extension for skinned mesh animation.
 *
 * <p>Holds a direct ByteBuffer of packed float[12] transforms (48 bytes each)
 * and a count. The buffer is passed directly to the C bridge.</p>
 */
public class InstanceInfoBoneTransformsEXT {

    public static final int MAX_BONES = 256;
    private static final int FLOATS_PER_BONE = 12;
    private static final int BYTES_PER_BONE = FLOATS_PER_BONE * 4;

    public ByteBuffer transformData;
    public int count;

    public InstanceInfoBoneTransformsEXT() {}

    /**
     * Packs an array of {@link Transform} objects into the internal
     * direct ByteBuffer for submission to the C bridge.
     */
    public void setBoneTransforms(Transform[] transforms) {
        Objects.requireNonNull(transforms, "transforms");
        if (transforms.length == 0 || transforms.length > MAX_BONES) {
            throw new IllegalArgumentException("Bone count must be 1.." + MAX_BONES
                    + ", got " + transforms.length);
        }
        // Validate before mutating any state, so a rejected call leaves the
        // previous transforms intact.
        for (int i = 0; i < transforms.length; i++) {
            if (transforms[i] == null || transforms[i].matrix == null
                    || transforms[i].matrix.length < FLOATS_PER_BONE) {
                throw new IllegalArgumentException("transforms[" + i
                        + "] must hold a float[" + FLOATS_PER_BONE + "] matrix");
            }
        }
        int bytes = Math.multiplyExact(transforms.length, BYTES_PER_BONE);
        if (transformData == null || !transformData.isDirect() || transformData.isReadOnly()
                || transformData.capacity() < bytes) {
            transformData = ByteBuffer.allocateDirect(bytes)
                    .order(ByteOrder.LITTLE_ENDIAN);
        }
        count = transforms.length;
        transformData.clear();
        transformData.order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < count; i++) {
            float[] m = transforms[i].matrix;
            for (int j = 0; j < FLOATS_PER_BONE; j++) {
                transformData.putFloat(m[j]);
            }
        }
        transformData.flip();
    }
}
