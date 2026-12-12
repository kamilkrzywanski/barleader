/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.image;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The box mean with its divisor as a reciprocal, the stretch through a table and the flattened
 * illumination read from the arrays give every byte the loops over {@code get} and {@code set} gave.
 */
class PixelLoopsTest {

    /** A window of bytes sums to at most 255 times its length, plus half its length: below 256 times. */
    @Test
    void reciprocalDividesEverySumOfAWindow() {
        for (int divisor = 1; divisor < BoxMean.RECIPROCAL_LIMIT; divisor++) {
            long reciprocal = BoxMean.reciprocal(divisor);
            for (int quotient = 0; quotient < 256; quotient++) {
                for (int rest : new int[]{0, divisor / 2, divisor - 1}) {
                    long n = (long) quotient * divisor + rest;
                    assertEquals(n / divisor, (n * reciprocal) >>> 32, divisor + " into " + n);
                }
            }
        }
    }

    @Test
    void boxMeanOfSmallAndRaggedSizes() {
        Random random = new Random(11);
        for (int width = 1; width <= 23; width++) {
            for (int height = 1; height <= 17; height += 2) {
                GrayU8 source = random(width, height, random);
                for (int radius = 1; radius <= 9; radius++) {
                    checkMean(source, radius);
                }
            }
        }
    }

    @Test
    void boxMeanOfAFrameAndOfWindowsPastTheReciprocal() {
        Random random = new Random(13);
        GrayU8 frame = random(1601, 1203, random);
        for (int radius : new int[]{1, 7, 15, 75}) {
            checkMean(frame, radius);
        }
        // a window of 4201 along the row, past the reciprocal, and one of 4095 just short of it
        checkMean(random(9000, 3, random), 2100);
        checkMean(random(3, 4400, random), 2047);
    }

    @Test
    void stretchOfLowContrastAndFlatImages() {
        Random random = new Random(17);
        for (int k = 0; k < 200; k++) {
            int lo = random.nextInt(200);
            int span = 1 + random.nextInt(255 - lo);
            GrayU8 source = new GrayU8(1 + random.nextInt(97), 1 + random.nextInt(61));
            for (int i = 0; i < source.data.length; i++) {
                source.data[i] = (byte) (lo + random.nextInt(span + 1));
            }
            GrayU8 expected = referenceStretch(source);
            GrayU8 actual = GrayImages.stretch(source);
            if (expected == source) {
                assertSame(source, actual);
            } else {
                assertArrayEquals(expected.data, actual.data, source.width + "x" + source.height + " from " + lo);
            }
        }
    }

    @Test
    void flattenedIllumination() {
        Random random = new Random(19);
        for (int[] size : new int[][]{{1, 1}, {7, 300}, {130, 9}, {257, 129}, {640, 480}}) {
            GrayU8 source = random(size[0], size[1], random);
            int radius = Math.max(8, Math.min(source.width, source.height) / 16);
            GrayU8 blur = referenceMean(source, radius);
            GrayU8 expected = new GrayU8(source.width, source.height);
            for (int y = 0; y < source.height; y++) {
                for (int x = 0; x < source.width; x++) {
                    expected.set(x, y, GrayImages.clamp(128 + (source.get(x, y) - blur.get(x, y)) * 3));
                }
            }
            assertArrayEquals(expected.data, GrayImages.flattenIllumination(source).data, size[0] + "x" + size[1]);
        }
    }

    private static void checkMean(GrayU8 source, int radius) {
        GrayU8 actual = new GrayU8(source.width, source.height);
        BoxMean.mean(source, actual, radius);
        assertArrayEquals(referenceMean(source, radius).data, actual.data,
                source.width + "x" + source.height + " radius " + radius);
    }

    /** The mean of the samples of the window inside the image, rounded half up, along the row and then down the column. */
    static GrayU8 referenceMean(GrayU8 source, int radius) {
        GrayU8 across = new GrayU8(source.width, source.height);
        for (int y = 0; y < source.height; y++) {
            for (int x = 0; x < source.width; x++) {
                int total = 0;
                int count = 0;
                for (int xx = Math.max(0, x - radius); xx <= Math.min(source.width - 1, x + radius); xx++) {
                    total += source.get(xx, y);
                    count++;
                }
                across.set(x, y, (total + count / 2) / count);
            }
        }
        GrayU8 out = new GrayU8(source.width, source.height);
        for (int y = 0; y < source.height; y++) {
            for (int x = 0; x < source.width; x++) {
                int total = 0;
                int count = 0;
                for (int yy = Math.max(0, y - radius); yy <= Math.min(source.height - 1, y + radius); yy++) {
                    total += across.get(x, yy);
                    count++;
                }
                out.set(x, y, (total + count / 2) / count);
            }
        }
        return out;
    }

    /** The stretch as it was before the table. */
    private static GrayU8 referenceStretch(GrayU8 gray) {
        int[] hist = new int[256];
        int total = gray.width * gray.height;
        for (int y = 0; y < gray.height; y++) {
            for (int x = 0; x < gray.width; x++) {
                hist[gray.get(x, y)]++;
            }
        }
        int lowCount = Math.max(1, total / 100);
        int lo = 0;
        int seen = 0;
        for (int i = 0; i < 256; i++) {
            seen += hist[i];
            if (seen >= lowCount) {
                lo = i;
                break;
            }
        }
        int hi = 255;
        seen = 0;
        for (int i = 255; i >= 0; i--) {
            seen += hist[i];
            if (seen >= lowCount) {
                hi = i;
                break;
            }
        }
        if (hi - lo < 8) {
            return gray;
        }
        GrayU8 out = new GrayU8(gray.width, gray.height);
        double scale = 255.0 / (hi - lo);
        for (int y = 0; y < gray.height; y++) {
            for (int x = 0; x < gray.width; x++) {
                out.set(x, y, GrayImages.clamp((int) Math.round((gray.get(x, y) - lo) * scale)));
            }
        }
        return out;
    }

    private static GrayU8 random(int width, int height, Random random) {
        GrayU8 image = new GrayU8(width, height);
        random.nextBytes(image.data);
        return image;
    }
}
