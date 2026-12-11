/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.image;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The tiled turn gives every byte the column walk it replaced gave, with and without a mask of rows. */
class RotateOrthogonalTest {
    private static final int[] DEGREES = {90, 180, 270, -90, -180, -270, 450, 540, 630, 720 + 90, -450};

    @Test
    void smallAndRaggedSizes() {
        Random random = new Random(7);
        int[][] sizes = {{1, 1}, {1, 2}, {2, 1}, {1, 37}, {37, 1}, {1, 100}, {100, 1}, {2, 2}, {31, 33}, {32, 32}, {33, 31},
                {64, 64}, {65, 63}, {300, 80}, {80, 300}, {127, 129}, {128, 128}, {257, 31}};
        for (int[] size : sizes) {
            GrayU8 source = random(size[0], size[1], random);
            for (int degrees : DEGREES) {
                for (boolean[] rows : masks(Math.floorMod(degrees, 360) == 180 ? size[1] : size[0], random)) {
                    check(source, degrees, rows);
                }
            }
        }
    }

    @Test
    void aLargeFrame() {
        Random random = new Random(11);
        GrayU8 source = random(3001, 2003, random);
        for (int degrees : new int[]{90, 180, 270}) {
            for (boolean[] rows : masks(degrees == 180 ? 2003 : 3001, random)) {
                check(source, degrees, rows);
            }
        }
    }

    @Test
    void randomSizes() {
        Random random = new Random(13);
        for (int k = 0; k < 200; k++) {
            GrayU8 source = random(1 + random.nextInt(200), 1 + random.nextInt(200), random);
            int degrees = 90 * (1 + random.nextInt(3));
            List<boolean[]> masks = masks(degrees == 180 ? source.height : source.width, random);
            check(source, degrees, masks.get(random.nextInt(masks.size())));
        }
    }

    /** null, all, none, random, a single row at each end and in the middle, runs at both ends. */
    static List<boolean[]> masks(int rows, Random random) {
        List<boolean[]> masks = new ArrayList<>();
        masks.add(null);
        masks.add(filled(rows, 0, rows));
        masks.add(new boolean[rows]);
        boolean[] scattered = new boolean[rows];
        for (int y = 0; y < rows; y++) {
            scattered[y] = random.nextInt(3) == 0;
        }
        masks.add(scattered);
        masks.add(filled(rows, 0, 1));
        masks.add(filled(rows, rows - 1, rows));
        masks.add(filled(rows, rows / 2, rows / 2 + 1));
        masks.add(filled(rows, 0, Math.min(rows, 45)));
        masks.add(filled(rows, Math.max(0, rows - 45), rows));
        boolean[] runs = new boolean[rows];
        for (int y = 0; y < rows; y++) {
            runs[y] = (y / 7) % 3 == 1;
        }
        masks.add(runs);
        return masks;
    }

    private static boolean[] filled(int rows, int from, int to) {
        boolean[] mask = new boolean[rows];
        for (int y = from; y < to; y++) {
            mask[y] = true;
        }
        return mask;
    }

    private static GrayU8 random(int width, int height, Random random) {
        GrayU8 image = new GrayU8(width, height);
        random.nextBytes(image.data);
        return image;
    }

    private static void check(GrayU8 source, int degrees, boolean[] rows) {
        Transformed turned = Geometry.rotateOrthogonal(source, degrees, rows);
        GrayU8 expected = reference(source, degrees, rows);
        String what = source.width + "x" + source.height + " by " + degrees + (rows == null ? "" : " with a mask");
        assertEquals(expected.width, turned.image().width, what);
        assertEquals(expected.height, turned.image().height, what);
        assertArrayEquals(expected.data, turned.image().data, what);
        assertEquals(Math.floorMod(degrees, 360), turned.degrees(), what);
        PixelMap map = Geometry.orthogonalMap(source.width, source.height, degrees);
        for (int[] p : new int[][]{{0, 0}, {expected.width - 1, 0}, {0, expected.height - 1}, {expected.width - 1, expected.height - 1}}) {
            assertEquals(map.toSource(p[0], p[1]), turned.toSource().toSource(p[0], p[1]), what);
        }
    }

    /** The turn as it was before the tiles: a column walk through the source for each output row. */
    static GrayU8 reference(GrayU8 source, int degreesClockwise, boolean[] rows) {
        int turns = Math.floorMod(degreesClockwise, 360);
        int width = source.width;
        int height = source.height;
        int newWidth = turns == 180 ? width : height;
        int newHeight = turns == 180 ? height : width;
        GrayU8 dest = new GrayU8(newWidth, newHeight);
        byte[] in = source.data;
        byte[] out = dest.data;
        int stride = source.stride;
        int start = source.startIndex;
        for (int y = 0; y < newHeight; y++) {
            if (rows != null && !rows[y]) {
                continue;
            }
            int to = y * newWidth;
            if (turns == 90) {
                for (int x = 0, from = start + (height - 1) * stride + y; x < newWidth; x++, from -= stride) {
                    out[to + x] = in[from];
                }
            } else if (turns == 180) {
                for (int x = 0, from = start + (height - 1 - y) * stride + width - 1; x < newWidth; x++, from--) {
                    out[to + x] = in[from];
                }
            } else {
                for (int x = 0, from = start + width - 1 - y; x < newWidth; x++, from += stride) {
                    out[to + x] = in[from];
                }
            }
        }
        return dest;
    }
}
