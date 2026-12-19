/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.preprocess;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

/**
 * Sauvola with its float box means a row at a time gives the frame the two passes over whole frames of floats gave,
 * pixel for pixel: the reference below is that code as it was.
 */
class SauvolaRowsTest {
    private static final float SAUVOLA_K = 0.3f;

    @Test
    void sauvolaIsThatOfTheWholeFrames() {
        Random random = new Random(41);
        int[][] sizes = {{1, 1}, {5, 3}, {3, 40}, {40, 3}, {64, 64}, {97, 61}, {200, 31}, {31, 200}, {300, 220}};
        for (int[] size : sizes) {
            for (int window : new int[]{3, 15, 31, 61}) {
                GrayU8 gray = new GrayU8(size[0], size[1]);
                int lo = random.nextInt(120);
                for (int i = 0; i < gray.data.length; i++) {
                    gray.data[i] = (byte) (lo + random.nextInt(256 - lo));
                }
                assertArrayEquals(sauvola(gray, window).data, Binarize.sauvola(gray, window).data,
                        size[0] + "x" + size[1] + " window " + window);
            }
        }
    }

    static float[] meanFloat(GrayU8 input, int radius) {
        int width = input.width;
        int height = input.height;
        float[] src = new float[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                src[y * width + x] = input.get(x, y);
            }
        }
        return meanFloat(src, width, height, radius);
    }

    static float[] meanFloat(float[] src, int width, int height, int radius) {
        if (radius <= 0) {
            throw new IllegalArgumentException("radius must be > 0");
        }
        if (src.length < width * height) {
            throw new IllegalArgumentException("buffer");
        }
        int length = radius * 2 + 1;
        float[] horizontal = new float[width * height];
        horizontal(src, horizontal, width, height, radius, length);
        float[] vertical = new float[width * height];
        vertical(horizontal, vertical, width, height, radius, length);
        return vertical;
    }

    static void horizontal(float[] input, float[] output, int width, int height, int offset, int length) {
        if (length > width) {
            direct(input, output, width, height, offset, true);
            return;
        }
        int offsetR = length - offset - 1;
        for (int y = 0; y < height; y++) {
            int row = y * width;
            int indexDest = row;
            int totalCount = length - offset;
            float total = 0.0f;
            if (offset > 0) {
                for (int i = 0; i < totalCount; i++) {
                    total += input[row + i];
                }
                output[indexDest++] = total / totalCount;
            }
            int count = totalCount;
            int end = totalCount;
            while (++count < length) {
                total += input[row + end];
                end++;
                output[indexDest++] = total / count;
            }
            int rightCount = offset + offsetR;
            int right = width - rightCount;
            indexDest = row + width - offsetR;
            total = 0.0f;
            count = rightCount;
            if (offsetR > 0) {
                for (int i = right; i < width; i++) {
                    total += input[row + i];
                }
                output[indexDest++] = total / count;
            }
            int drop = right;
            while (--count > offset) {
                total -= input[row + drop];
                drop++;
                output[indexDest++] = total / count;
            }
            int indexIn = row;
            int indexOut = row + offset;
            total = 0.0f;
            for (int i = 0; i < length; i++) {
                total += input[indexIn++];
            }
            output[indexOut++] = total / length;
            int innerEnd = row + width - offsetR;
            while (indexOut < innerEnd) {
                total -= input[indexIn - length];
                total += input[indexIn];
                indexIn++;
                output[indexOut++] = total / length;
            }
        }
    }

    static void vertical(float[] input, float[] output, int width, int height, int offset, int length) {
        if (length > height) {
            direct(input, output, width, height, offset, false);
            return;
        }
        float[] totals = new float[width];
        for (int count = length - offset; count < length; count++) {
            if (count == length - offset) {
                System.arraycopy(input, 0, totals, 0, width);
                for (int y = 1; y < count; y++) {
                    int row = y * width;
                    for (int x = 0; x < width; x++) {
                        totals[x] += input[row + x];
                    }
                }
            } else {
                int row = (count - 1) * width;
                for (int x = 0; x < width; x++) {
                    totals[x] += input[row + x];
                }
            }
            int outRow = (count - (length - offset)) * width;
            for (int x = 0; x < width; x++) {
                output[outRow + x] = totals[x] / count;
            }
        }
        for (int yStart = height - length + 1; yStart < height - offset; yStart++) {
            if (yStart == height - length + 1) {
                int row = yStart * width;
                System.arraycopy(input, row, totals, 0, width);
                for (int y = yStart + 1; y < height; y++) {
                    int src = y * width;
                    for (int x = 0; x < width; x++) {
                        totals[x] += input[src + x];
                    }
                }
            } else {
                int row = (yStart - 1) * width;
                for (int x = 0; x < width; x++) {
                    totals[x] -= input[row + x];
                }
            }
            int count = height - yStart;
            int outRow = (yStart + offset) * width;
            for (int x = 0; x < width; x++) {
                output[outRow + x] = totals[x] / count;
            }
        }
        float divisor = length;
        int step = length * width;
        System.arraycopy(input, 0, totals, 0, width);
        for (int y = 1; y < length; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                totals[x] += input[row + x];
            }
        }
        int out = offset * width;
        for (int x = 0; x < width; x++) {
            output[out + x] = totals[x] / divisor;
        }
        for (int y = 0; y < height - length; y++) {
            int src = y * width;
            out = (offset + y + 1) * width;
            for (int x = 0; x < width; x++) {
                float total = totals[x] - input[src + x];
                total += input[src + x + step];
                output[out + x] = total / divisor;
                totals[x] = total;
            }
        }
    }

    static void direct(float[] input, float[] output, int width, int height, int radius, boolean horizontal) {
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                float total = 0.0f;
                int count = 0;
                if (horizontal) {
                    int x0 = Math.max(0, x - radius);
                    int x1 = Math.min(width - 1, x + radius);
                    for (int xx = x0; xx <= x1; xx++) {
                        total += input[y * width + xx];
                        count++;
                    }
                } else {
                    int y0 = Math.max(0, y - radius);
                    int y1 = Math.min(height - 1, y + radius);
                    for (int yy = y0; yy <= y1; yy++) {
                        total += input[yy * width + x];
                        count++;
                    }
                }
                output[y * width + x] = total / count;
            }
        }
    }

    static GrayU8 sauvola(GrayU8 gray, int window) {
        int radius = window / 2;
        float[] mean = meanFloat(gray, radius);
        float[] squares = meanOfSquares(gray, radius);
        float maxStdev = 0.0f;
        float[] stdev = new float[mean.length];
        for (int i = 0; i < mean.length; i++) {
            float variance = squares[i] - mean[i] * mean[i];
            float deviation = (float) Math.sqrt(variance);
            stdev[i] = deviation;
            if (deviation > maxStdev) {
                maxStdev = deviation;
            }
        }
        GrayU8 binary = new GrayU8(gray.width, gray.height);
        int i = 0;
        for (int y = 0; y < gray.height; y++) {
            for (int x = 0; x < gray.width; x++, i++) {
                float ratio = maxStdev == 0.0f ? 0.0f : stdev[i] / maxStdev;
                float threshold = mean[i] * (1.0f + SAUVOLA_K * (ratio - 1.0f));
                binary.set(x, y, gray.get(x, y) <= threshold ? 1 : 0);
            }
        }
        return binary;
    }

    static float[] meanOfSquares(GrayU8 gray, int radius) {
        int width = gray.width;
        int height = gray.height;
        float[] src = new float[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                float value = gray.get(x, y);
                src[y * width + x] = value * value;
            }
        }
        return meanFloat(src, width, height, radius);
    }
}
