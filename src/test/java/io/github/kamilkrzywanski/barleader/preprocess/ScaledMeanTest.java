/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.preprocess;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The threshold against a scaled mean, looked up by mean, is the float comparison it replaced for every pixel and mean. */
class ScaledMeanTest {

    @Test
    void everyPixelAgainstEveryMean() {
        GrayU8 gray = new GrayU8(256, 256);
        GrayU8 mean = new GrayU8(256, 256);
        for (int y = 0; y < 256; y++) {
            for (int x = 0; x < 256; x++) {
                gray.set(x, y, x);
                mean.set(x, y, y);
            }
        }
        GrayU8 binary = Binarize.belowScaledMean(gray, mean);
        for (int y = 0; y < 256; y++) {
            for (int x = 0; x < 256; x++) {
                float threshold = y * 0.95f;
                assertEquals(x <= threshold ? 1 : 0, binary.get(x, y), x + " against a mean of " + y);
            }
        }
    }
}
