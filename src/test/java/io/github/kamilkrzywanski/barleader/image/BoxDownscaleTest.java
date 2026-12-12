/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.image;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The box average of each factor gives every byte the loop over {@code get} it replaced gave. */
class BoxDownscaleTest {

    @Test
    void smallAndRaggedSizes() {
        Random random = new Random(3);
        for (int factor = 1; factor <= 7; factor++) {
            for (int width = factor; width <= factor * 5 + 3; width++) {
                for (int height = factor; height <= factor * 3 + 2; height++) {
                    check(random(width, height, random), factor);
                }
            }
        }
    }

    @Test
    void constantAndExtremeImages() {
        for (int factor = 1; factor <= 6; factor++) {
            for (int value : new int[]{0, 1, 127, 128, 254, 255}) {
                GrayU8 source = new GrayU8(41, 23);
                Arrays.fill(source.data, (byte) value);
                check(source, factor);
            }
        }
    }

    @Test
    void randomSizes() {
        Random random = new Random(5);
        for (int k = 0; k < 300; k++) {
            int factor = 2 + random.nextInt(4);
            check(random(factor + random.nextInt(400), factor + random.nextInt(300), random), factor);
        }
    }

    @Test
    void aLargeFrame() {
        Random random = new Random(9);
        GrayU8 source = random(4001, 3003, random);
        for (int factor = 2; factor <= 5; factor++) {
            check(source, factor);
        }
    }

    private static GrayU8 random(int width, int height, Random random) {
        GrayU8 image = new GrayU8(width, height);
        random.nextBytes(image.data);
        return image;
    }

    private static void check(GrayU8 source, int factor) {
        GrayU8 expected = reference(source, factor);
        GrayU8 actual = Geometry.boxDownscale(source, factor);
        String what = source.width + "x" + source.height + " by " + factor;
        assertEquals(expected.width, actual.width, what);
        assertEquals(expected.height, actual.height, what);
        assertArrayEquals(expected.data, actual.data, what);
    }

    /** The box average as it was before the loops of each factor. */
    static GrayU8 reference(GrayU8 source, int factor) {
        int width = source.width / factor;
        int height = source.height / factor;
        GrayU8 dest = new GrayU8(width, height);
        int bias = (factor * factor) / 2;
        int area = factor * factor;
        for (int dy = 0; dy < height; dy++) {
            int originY = dy * factor;
            for (int dx = 0; dx < width; dx++) {
                int sum = bias;
                int originX = dx * factor;
                for (int ty = 0; ty < factor; ty++) {
                    for (int tx = 0; tx < factor; tx++) {
                        sum += source.get(originX + tx, originY + ty);
                    }
                }
                dest.set(dx, dy, sum / area);
            }
        }
        return dest;
    }
}
