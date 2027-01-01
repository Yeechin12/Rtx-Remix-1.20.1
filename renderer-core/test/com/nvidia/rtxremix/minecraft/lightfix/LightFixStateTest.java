/*
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.lightfix;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nvidia.rtxremix.TexturePurpose;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LightFixStateTest {

    @BeforeEach
    @AfterEach
    void reset() {
        LightFixState.enabled = false;
        LightFixState.textureBlendFix = true;
        LightFixState.skySizeScale = 1.0f;
        LightFixState.glassDepthPercent = 100;
        LightFixState.waterBluePercent = 100;
    }

    @Test
    void everythingIsInertWhileTheFixIsOff() {
        LightFixState.glassDepthPercent = 300;
        LightFixState.waterBluePercent = 50;
        LightFixState.skySizeScale = 8.0f;
        assertEquals(0.35f, LightFixState.glassMeasure(0.35f), 0.0f);
        assertEquals(0.89f, LightFixState.waterBlue(0.89f), 0.0f);
        assertEquals(0.53f, LightFixState.skyDiameter(0.53f), 0.0f);
        long hash = 0x123456789ABC0000L;
        assertEquals(hash, LightFixState.texHash(hash, 4096, 4096, TexturePurpose.COLOR));
        // Even a hash that happens to carry the mip mark is untouched while off.
        long marked = hash | LightFixState.MIP_MARK;
        assertEquals(marked, LightFixState.texHash(marked, 4096, 4096, TexturePurpose.COLOR));
        assertEquals(marked, LightFixState.texHash(marked, 256, 256, TexturePurpose.COLOR));
    }

    @Test
    void glassDepthShortensTheMeasurementDistanceButStaysBelowHalfAMetre() {
        LightFixState.enabled = true;
        assertEquals(0.35f, LightFixState.glassMeasure(0.35f), 0.0f);
        LightFixState.glassDepthPercent = 200;
        assertEquals(0.175f, LightFixState.glassMeasure(0.35f), 1.0e-6f);
        LightFixState.glassDepthPercent = 75;
        assertTrue(LightFixState.glassMeasure(0.35f) < 0.5f);
    }

    @Test
    void waterBlueMovesTheBlueChannelBothWays() {
        LightFixState.enabled = true;
        LightFixState.waterBluePercent = 50;
        assertTrue(LightFixState.waterBlue(0.89f) < 0.89f);
        LightFixState.waterBluePercent = 150;
        assertTrue(LightFixState.waterBlue(0.89f) > 0.89f);
    }

    @Test
    void onlyTheSunAndMoonDiametersAreScaled() {
        LightFixState.enabled = true;
        LightFixState.skySizeScale = 4.0f;
        assertEquals(0.53f * 4.0f, LightFixState.skyDiameter(0.53f), 1.0e-6f);
        assertEquals(0.52f * 4.0f, LightFixState.skyDiameter(0.52f), 1.0e-6f);
        assertEquals(1.0f, LightFixState.skyDiameter(1.0f), 0.0f);
    }

    @Test
    void largeColourAtlasesCarryTheMipMark() {
        LightFixState.enabled = true;
        long hash = 0x123456789ABCDEF0L;
        long marked = LightFixState.texHash(hash, 4096, 4096, TexturePurpose.COLOR);
        assertEquals(LightFixState.MIP_MARK, marked & 0xFFFFL);
        // The displaced low 16 bits are xor-folded into bits 16..31, not dropped.
        long folded = hash ^ ((hash & 0xFFFFL) << 16);
        assertEquals(folded & ~0xFFFFL, marked & ~0xFFFFL);
        long lowOnlyDifference = hash ^ 0x00FFL;
        assertNotEquals(marked,
                LightFixState.texHash(lowOnlyDifference, 4096, 4096, TexturePurpose.COLOR));
    }

    @Test
    void smallTexturesAndHeightMapsAreNotMarked() {
        LightFixState.enabled = true;
        long hash = 0x123456789ABCDEF0L;
        assertEquals(hash, LightFixState.texHash(hash, 1024, 1024, TexturePurpose.COLOR));
        assertEquals(hash, LightFixState.texHash(hash, 4096, 4096, TexturePurpose.HEIGHTMAP));
        LightFixState.textureBlendFix = false;
        assertEquals(hash, LightFixState.texHash(hash, 4096, 4096, TexturePurpose.COLOR));
    }

    @Test
    void anUnmarkedHashNeverCarriesTheMarkByChance() {
        LightFixState.enabled = true;
        long collides = 0x123456789ABC0000L | LightFixState.MIP_MARK;
        long fixed = LightFixState.texHash(collides, 256, 256, TexturePurpose.COLOR);
        assertNotEquals(LightFixState.MIP_MARK, fixed & 0xFFFFL);
        assertEquals(collides >>> 1, fixed >>> 1);
        // With the blend fix off the same hash passes through unchanged.
        LightFixState.textureBlendFix = false;
        assertEquals(collides, LightFixState.texHash(collides, 256, 256, TexturePurpose.COLOR));
    }

    @Test
    void liveChannelIsExactlyTheShippedValueWhenOffAndAboveTheThresholdWhenOn() {
        assertEquals("20", LightFixState.noiseScale(false, 100, 150));
        float on = Float.parseFloat(LightFixState.noiseScale(true, 25, 0));
        assertTrue(on > 20.0005f);
    }

    @Test
    void liveChannelRoundTripsSaturationAndPaneDepth() {
        for (int saturation = 25; saturation <= 200; saturation += 5) {
            for (int pane = 0; pane <= 280; pane += 10) {
                float value = Float.parseFloat(LightFixState.noiseScale(true, saturation, pane));
                // what the shader does: m = (value - 20) * 2^19, saturation = (m - 512) >> 6, pane = (m - 512) & 63
                int m = Math.round((value - 20.0f) * 524288.0f);
                assertEquals(saturation, (m - 512) >> 6, "saturation " + saturation + " pane " + pane);
                assertEquals(Math.min(63, Math.round(pane / 5.0f)), (m - 512) & 63, "pane " + pane);
            }
        }
    }
}
