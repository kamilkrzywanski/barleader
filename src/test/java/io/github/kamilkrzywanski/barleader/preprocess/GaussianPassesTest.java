/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.preprocess;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

/**
 * The row and column passes of the Gaussian threshold give every byte the loops they replaced gave,
 * kept here as the reference.
 */
class GaussianPassesTest {

    @Test
    void everyKernelOnRowsShorterAndLongerThanIt() {
        Random random = new Random(21);
        for (int radius = 0; radius <= 40; radius++) {
            int[] kernel = Binarize.gaussianKernel(radius);
            for (int width : new int[]{1, 2, 3, radius, radius + 1, 2 * radius, 2 * radius + 1, 2 * radius + 2, 2 * radius + 3,
                    5 * radius + 7, 333}) {
                if (width < 1) {
                    continue;
                }
                check(random(width, 1 + random.nextInt(4), random), kernel);
            }
        }
    }

    @Test
    void constantImages() {
        for (int value : new int[]{0, 1, 128, 254, 255}) {
            GrayU8 gray = new GrayU8(517, 9);
            Arrays.fill(gray.data, (byte) value);
            for (int radius : new int[]{0, 1, 5, 12, 31, 60}) {
                check(gray, Binarize.gaussianKernel(radius));
            }
        }
    }

    @Test
    void randomSizesAndWindows() {
        Random random = new Random(23);
        for (int k = 0; k < 200; k++) {
            check(random(1 + random.nextInt(900), 1 + random.nextInt(20), random), Binarize.gaussianKernel(random.nextInt(80)));
        }
    }

    @Test
    void aLargeFrameWithTheWindowsOfAggressiveMode() {
        Random random = new Random(29);
        GrayU8 gray = random(3001, 211, random);
        for (int window : new int[]{15, 31, 51, 75, 101}) {
            check(gray, Binarize.gaussianKernel(window / 2));
        }
    }

    @Test
    void kernelsAtAndPastTheBoundOfExactFloats() {
        Random random = new Random(31);
        GrayU8 gray = random(700, 5, random);
        // weights of 65,793 and more take the loop of the ends for every pixel; 255 white pixels a tap
        // there sum to 2^24 and past it
        for (int middle : new int[]{1000, 21_931, 21_932, 30_000, 1 << 20}) {
            check(gray, new int[]{middle, middle, middle});
            check(gray, new int[]{1, middle / 3, middle, middle / 3, 1});
        }
        GrayU8 white = new GrayU8(400, 3);
        Arrays.fill(white.data, (byte) 255);
        for (int middle : new int[]{21_930, 21_931, 21_932}) {
            check(white, new int[]{middle, middle, middle});
        }
    }

    private static GrayU8 random(int width, int height, Random random) {
        GrayU8 gray = new GrayU8(width, height);
        random.nextBytes(gray.data);
        return gray;
    }

    @Test
    void columnsOfEveryKernelOnImagesShorterAndTallerThanIt() {
        Random random = new Random(37);
        for (int radius = 0; radius <= 40; radius++) {
            int[] kernel = Binarize.gaussianKernel(radius);
            for (int height : new int[]{1, 2, 3, radius, radius + 1, 2 * radius, 2 * radius + 1, 2 * radius + 2, 5 * radius + 7, 97}) {
                if (height < 1) {
                    continue;
                }
                check(random(1 + random.nextInt(40), height, random), kernel);
            }
        }
    }

    private static void check(GrayU8 gray, int[] kernel) {
        String what = gray.width + "x" + gray.height + " with a kernel of " + kernel.length;
        assertArrayEquals(reference(gray, kernel).data, Binarize.rows(gray, kernel).data, "rows of " + what);
        assertArrayEquals(referenceColumns(gray, kernel).data, Binarize.columns(gray, kernel).data, "columns of " + what);
    }

    /** The row pass as it was: for each pixel the nested boxes of the kernel, one after another. */
    static GrayU8 reference(GrayU8 input, int[] kernel) {
        int[][] boxes = boxes(kernel);
        int[] half = boxes[0];
        int[] step = boxes[1];
        int width = input.width;
        int reach = half.length == 0 ? 0 : half[0];
        int weight = 0;
        for (int b = 0; b < half.length; b++) {
            weight += step[b] * (2 * half[b] + 1);
        }
        GrayU8 out = new GrayU8(width, input.height);
        int[] prefix = new int[width + 1];
        for (int y = 0; y < input.height; y++) {
            for (int x = 0; x < width; x++) {
                prefix[x + 1] = prefix[x] + input.get(x, y);
            }
            for (int x = 0; x < width; x++) {
                int total = 0;
                int used = 0;
                if (x >= reach && x + reach < width) {
                    for (int b = 0; b < half.length; b++) {
                        total += step[b] * (prefix[x + half[b] + 1] - prefix[x - half[b]]);
                    }
                    used = weight;
                } else {
                    for (int b = 0; b < half.length; b++) {
                        int from = Math.max(0, x - half[b]);
                        int to = Math.min(width, x + half[b] + 1);
                        total += step[b] * (prefix[to] - prefix[from]);
                        used += step[b] * (to - from);
                    }
                }
                out.set(x, y, (total + used / 2) / used);
            }
        }
        return out;
    }

    /** The column pass as it was: each box's running sum moved a row with a pass of its own, then added to the totals. */
    static GrayU8 referenceColumns(GrayU8 input, int[] kernel) {
        int[][] boxes = boxes(kernel);
        int[] half = boxes[0];
        int[] step = boxes[1];
        int weight = 0;
        for (int value : kernel) {
            weight += value;
        }
        int width = input.width;
        int height = input.height;
        int[][] sums = new int[half.length][width];
        int[] low = new int[half.length];
        int[] high = new int[half.length];
        for (int b = 0; b < half.length; b++) {
            high[b] = Math.min(height - 1, half[b]);
            for (int r = 0; r <= high[b]; r++) {
                addRow(input, r, sums[b], 1);
            }
        }
        GrayU8 out = new GrayU8(width, height);
        int[] total = new int[width];
        for (int y = 0; y < height; y++) {
            int used = 0;
            Arrays.fill(total, 0);
            for (int b = 0; b < half.length; b++) {
                if (y > 0) {
                    int from = Math.max(0, y - half[b]);
                    if (from > low[b]) {
                        addRow(input, low[b], sums[b], -1);
                        low[b] = from;
                    }
                    int to = Math.min(height - 1, y + half[b]);
                    if (to > high[b]) {
                        addRow(input, to, sums[b], 1);
                        high[b] = to;
                    }
                }
                used += step[b] * (high[b] - low[b] + 1);
                int[] sum = sums[b];
                int add = step[b];
                for (int x = 0; x < width; x++) {
                    total[x] += add * sum[x];
                }
            }
            for (int x = 0; x < width; x++) {
                int value = used == weight
                        ? (int) ((total[x] + weight / 2) * (1.0 / weight))
                        : (total[x] + used / 2) / used;
                out.set(x, y, value);
            }
        }
        return out;
    }

    private static void addRow(GrayU8 input, int y, int[] sum, int sign) {
        for (int x = 0; x < input.width; x++) {
            sum[x] += sign * input.get(x, y);
        }
    }

    /** The nested boxes of a kernel, as {@code Binarize} cuts it. */
    private static int[][] boxes(int[] kernel) {
        int radius = kernel.length / 2;
        int[] half = new int[kernel.length];
        int[] step = new int[kernel.length];
        int count = 0;
        int previous = 0;
        for (int offset = radius; offset >= 0; offset--) {
            int value = kernel[radius + offset];
            if (value > previous) {
                half[count] = offset;
                step[count] = value - previous;
                count++;
                previous = value;
            }
        }
        return new int[][]{Arrays.copyOf(half, count), Arrays.copyOf(step, count)};
    }
}
