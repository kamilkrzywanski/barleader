/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.preprocess;

import io.github.kamilkrzywanski.barleader.image.BlackMatrix;
import io.github.kamilkrzywanski.barleader.image.BoxMean;
import io.github.kamilkrzywanski.barleader.image.GrayU8;

/**
 * Global and local thresholds. A dark pixel is 1 and a light pixel is 0, the same polarity the
 * ladder already feeds to {@code binaryToLuma}.
 */
final class Binarize {
    private static final float MEAN_SCALE = 0.95f;
    private static final float SAUVOLA_K = 0.3f;
    /** Frames up to this many pixels get the Gaussian kernel itself in {@link #localGaussian}. */
    private static final long EXACT_GAUSSIAN_PIXELS = 16_000_000L;

    private Binarize() {
    }

    static GrayU8 otsu(GrayU8 gray) {
        return thresholdDown(gray, otsuThreshold(gray));
    }

    static int otsuThreshold(GrayU8 gray) {
        int[] histogram = new int[256];
        int total = gray.width * gray.height;
        for (int y = 0; y < gray.height; y++) {
            for (int x = 0; x < gray.width; x++) {
                histogram[gray.get(x, y)]++;
            }
        }
        double length = 256.0;
        double sum = 0.0;
        for (int i = 0; i < 256; i++) {
            sum += (i / length) * histogram[i];
        }
        double sumB = 0.0;
        int background = 0;
        double best = 0.0;
        int threshold = 0;
        for (int i = 0; i < 256; i++) {
            background += histogram[i];
            if (background == 0) {
                continue;
            }
            int foreground = total - background;
            if (foreground == 0) {
                break;
            }
            sumB += (i / length) * histogram[i];
            double meanB = sumB / background;
            double meanF = (sum - sumB) / foreground;
            double between = (double) background * (double) foreground * (meanB - meanF) * (meanB - meanF);
            if (between > best) {
                best = between;
                threshold = i;
            }
        }
        return threshold;
    }

    /**
     * {@link #localMean} as black bits: the means come a row at a time ({@link BoxMean#rows}), so neither they
     * nor the thresholded frame take a frame of their own, 40 MB at 20 megapixels.
     */
    static BlackMatrix localMeanBits(GrayU8 gray, int window) {
        int[] largest = largestBelowScaledMean();
        BlackMatrix bits = BlackMatrix.blank(gray.width, gray.height);
        boolean[] row = new boolean[gray.width];
        BoxMean.rows(gray, window / 2, (y, mean) -> {
            int from = gray.startIndex + y * gray.stride;
            for (int x = 0; x < gray.width; x++) {
                row[x] = (gray.data[from + x] & 255) <= largest[mean[x] & 255];
            }
            bits.setRow(y, row);
        });
        return bits;
    }

    /** {@link #otsu} as black bits, without the thresholded frame. */
    static BlackMatrix otsuBits(GrayU8 gray) {
        int threshold = otsuThreshold(gray);
        BlackMatrix bits = BlackMatrix.blank(gray.width, gray.height);
        boolean[] row = new boolean[gray.width];
        for (int y = 0; y < gray.height; y++) {
            int from = gray.startIndex + y * gray.stride;
            for (int x = 0; x < gray.width; x++) {
                row[x] = (gray.data[from + x] & 255) <= threshold;
            }
            bits.setRow(y, row);
        }
        return bits;
    }

    /** {@code window} is the odd kernel width. The blur radius is half of that. */
    static GrayU8 localMean(GrayU8 gray, int window) {
        GrayU8 mean = new GrayU8(gray.width, gray.height);
        BoxMean.mean(gray, mean, window / 2);
        return belowScaledMean(gray, mean);
    }

    /**
     * 1 where a pixel of {@code gray} is at most {@link #MEAN_SCALE} times the pixel of {@code mean},
     * else 0. Whether {@code g <= m * MEAN_SCALE} only falls once as {@code g} rises, so for each of
     * the 256 means it is {@code g} up to the largest that passes, looked up instead of multiplied.
     */
    static GrayU8 belowScaledMean(GrayU8 gray, GrayU8 mean) {
        int[] largest = largestBelowScaledMean();
        GrayU8 binary = new GrayU8(gray.width, gray.height);
        byte[] src = gray.data;
        byte[] limit = mean.data;
        byte[] dst = binary.data;
        for (int y = 0; y < gray.height; y++) {
            int from = gray.startIndex + y * gray.stride;
            int at = mean.startIndex + y * mean.stride;
            int to = y * gray.width;
            for (int x = 0; x < gray.width; x++) {
                dst[to + x] = (byte) ((src[from + x] & 255) <= largest[limit[at + x] & 255] ? 1 : 0);
            }
        }
        return binary;
    }

    /**
     * A local threshold against a Gaussian blur of sigma {@code (window + 1) / 5}, a kernel of
     * integers {@code window} wide. Applied tap by tap it cost one product per tap and pixel, and
     * the window grows with the image: on a 100-megapixel frame about 1.5e11 operations, minutes in
     * one step that no budget stopped. The kernel steps down from about 22 at its middle to 1 at
     * its ends, so it is a sum of about 22 nested boxes, and each pass adds up, per box, a prefix
     * sum along the row or a running sum down the column: the same pixels at a cost that does not
     * grow with the window. Past 16 megapixels, where even that takes seconds, three box means of
     * equal width stand for the kernel, their variance three times {@code (w * w - 1) / 12}: on the
     * public tapirscan benchmark that approximation lost two labelled EAN-8 under uneven light and
     * read one wrong one.
     */
    static GrayU8 localGaussian(GrayU8 gray, int window) {
        GrayU8 blur;
        if ((long) gray.width * gray.height <= EXACT_GAUSSIAN_PIXELS) {
            int[] kernel = gaussianKernel(window / 2);
            blur = columns(rows(gray, kernel), kernel);
        } else {
            double sigma = window / 5.0;
            int box = Math.max(1, (int) Math.round((Math.sqrt(4.0 * sigma * sigma + 1.0) - 1.0) / 2.0));
            blur = new GrayU8(gray.width, gray.height);
            GrayU8 pass = new GrayU8(gray.width, gray.height);
            BoxMean.mean(gray, blur, box);
            BoxMean.mean(blur, pass, box);
            BoxMean.mean(pass, blur, box);
        }
        return belowScaledMean(gray, blur);
    }

    /** Odd integer Gaussian. Sigma is {@code (2 * radius + 1) / 5}, then scaled the way an integer kernel is. */
    static int[] gaussianKernel(int radius) {
        double sigma = (radius * 2.0 + 1.0) / 5.0;
        int width = radius * 2 + 1;
        double[] pdf = new double[width];
        double max = 0.0;
        for (int i = 0; i < width; i++) {
            double sample = radius - i;
            pdf[i] = Math.exp(-sample * sample / (2.0 * sigma * sigma)) / (sigma * Math.sqrt(2.0 * Math.PI));
            max = Math.max(max, pdf[i]);
        }
        double floor = max * 0.01;
        double min = Double.MAX_VALUE;
        for (double value : pdf) {
            if (value < min && value >= floor) {
                min = value;
            }
        }
        int[] kernel = new int[width];
        for (int i = 0; i < width; i++) {
            kernel[i] = (int) (pdf[i] / min);
        }
        return kernel;
    }

    /**
     * The nested boxes of a symmetric kernel that falls off from its middle: {@code [0]} the half
     * widths, {@code [1]} what each adds, so that the tap at offset {@code t} is the sum of the
     * additions of the boxes at least {@code |t|} wide.
     */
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
        return new int[][]{java.util.Arrays.copyOf(half, count), java.util.Arrays.copyOf(step, count)};
    }

    /** The kernel along each row; near the ends only the taps inside the row count. */
    static GrayU8 rows(GrayU8 input, int[] kernel) {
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
        byte[] in = input.data;
        byte[] dest = out.data;
        int[] prefix = new int[width + 1];
        float[] total = new float[width];
        // Where the whole kernel covers a pixel, each box is added along the row in turn, so the loop
        // over the pixels is the inner one. The totals are floats: every term and partial sum is a whole
        // number no larger than 255 times the weight, which a float holds exactly below 2^24, and an
        // array of another type than the prefix sums lets the loop run on vectors. A heavier kernel
        // takes the loop of the ends for every pixel, which gives the same value inside the row.
        boolean exact = weight > 0 && 255L * weight < 1 << 24;
        int from = exact ? Math.min(reach, width) : width;
        int to = exact ? Math.max(from, width - reach) : width;
        int bias = weight / 2;
        for (int y = 0; y < input.height; y++) {
            int row = input.startIndex + y * input.stride;
            for (int x = 0; x < width; x++) {
                prefix[x + 1] = prefix[x] + (in[row + x] & 0xFF);
            }
            int at = y * width;
            java.util.Arrays.fill(total, from, to, 0);
            for (int b = 0; b < half.length; b++) {
                int add = step[b];
                int above = half[b] + 1;
                int below = half[b];
                for (int x = from; x < to; x++) {
                    total[x] += add * (prefix[x + above] - prefix[x - below]);
                }
            }
            for (int x = from; x < to; x++) {
                dest[at + x] = (byte) (((int) total[x] + bias) / weight);
            }
            for (int x = 0; x < from; x++) {
                dest[at + x] = (byte) border(prefix, half, step, width, x);
            }
            for (int x = to; x < width; x++) {
                dest[at + x] = (byte) border(prefix, half, step, width, x);
            }
        }
        return out;
    }

    /** A pixel of {@link #rows} the kernel runs off the row at: only the taps inside the row count. */
    private static int border(int[] prefix, int[] half, int[] step, int width, int x) {
        int total = 0;
        int used = 0;
        for (int b = 0; b < half.length; b++) {
            int from = Math.max(0, x - half[b]);
            int to = Math.min(width, x + half[b] + 1);
            total += step[b] * (prefix[to] - prefix[from]);
            used += step[b] * (to - from);
        }
        return (total + used / 2) / used;
    }

    /**
     * The kernel down each column, from one running sum of rows per box; a column the whole kernel
     * covers is divided as the tap by tap pass did.
     */
    static GrayU8 columns(GrayU8 input, int[] kernel) {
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
        byte[] in = input.data;
        byte[] dest = out.data;
        int[] total = new int[width];
        for (int y = 0; y < height; y++) {
            int used = 0;
            java.util.Arrays.fill(total, 0);
            for (int b = 0; b < half.length; b++) {
                // The row leaving the box and the row entering it, as offsets into the array, or -1:
                // both move its running sum in one pass, the same whole numbers as when each had a
                // pass of its own.
                int leaving = -1;
                int entering = -1;
                if (y > 0) {
                    int from = Math.max(0, y - half[b]);
                    if (from > low[b]) {
                        leaving = input.startIndex + low[b] * input.stride;
                        low[b] = from;
                    }
                    int to = Math.min(height - 1, y + half[b]);
                    if (to > high[b]) {
                        entering = input.startIndex + to * input.stride;
                        high[b] = to;
                    }
                }
                used += step[b] * (high[b] - low[b] + 1);
                slide(in, leaving, entering, sums[b], total, step[b], width);
            }
            int at = y * width;
            for (int x = 0; x < width; x++) {
                int value = used == weight
                        ? (int) ((total[x] + weight / 2) * (1.0 / weight))
                        : (total[x] + used / 2) / used;
                dest[at + x] = (byte) value;
            }
        }
        return out;
    }

    /**
     * Row {@code leaving} out of the running sum {@code sum} of a box and row {@code entering} into it,
     * each an offset into {@code in} or -1 for none, in one pass, then the sum times {@code add} into
     * {@code total} in another: a pass that stored into both int arrays did not run on vectors.
     */
    private static void slide(byte[] in, int leaving, int entering, int[] sum, int[] total, int add, int width) {
        if (leaving >= 0 && entering >= 0) {
            for (int x = 0; x < width; x++) {
                sum[x] += (in[entering + x] & 0xFF) - (in[leaving + x] & 0xFF);
            }
        } else if (leaving >= 0) {
            for (int x = 0; x < width; x++) {
                sum[x] -= in[leaving + x] & 0xFF;
            }
        } else if (entering >= 0) {
            for (int x = 0; x < width; x++) {
                sum[x] += in[entering + x] & 0xFF;
            }
        }
        for (int x = 0; x < width; x++) {
            total[x] += add * sum[x];
        }
    }

    private static void addRow(GrayU8 input, int y, int[] sum, int sign) {
        int row = input.startIndex + y * input.stride;
        for (int x = 0; x < input.width; x++) {
            sum[x] += sign * (input.data[row + x] & 0xFF);
        }
    }

    /**
     * The Sauvola threshold. Its deviations are measured against the largest of the frame, which is known only
     * once every mean is, so the means of the gray and of its squares come a row at a time twice
     * ({@link BoxMean.FloatRows}): once for that largest deviation and once for the threshold. Kept for the second
     * look, they took four frames of floats, 320 MB at 20 megapixels, and set the peak of aggressive mode.
     */
    static GrayU8 sauvola(GrayU8 gray, int window) {
        int radius = window / 2;
        float maxStdev = 0.0f;
        BoxMean.FloatRows means = means(gray, radius, false);
        BoxMean.FloatRows squares = means(gray, radius, true);
        for (int y = 0; y < gray.height; y++) {
            float[] mean = means.next();
            float[] square = squares.next();
            for (int x = 0; x < gray.width; x++) {
                float variance = square[x] - mean[x] * mean[x];
                float deviation = (float) Math.sqrt(variance);
                if (deviation > maxStdev) {
                    maxStdev = deviation;
                }
            }
        }
        GrayU8 binary = new GrayU8(gray.width, gray.height);
        means = means(gray, radius, false);
        squares = means(gray, radius, true);
        for (int y = 0; y < gray.height; y++) {
            float[] mean = means.next();
            float[] square = squares.next();
            for (int x = 0; x < gray.width; x++) {
                float variance = square[x] - mean[x] * mean[x];
                float deviation = (float) Math.sqrt(variance);
                float ratio = maxStdev == 0.0f ? 0.0f : deviation / maxStdev;
                float threshold = mean[x] * (1.0f + SAUVOLA_K * (ratio - 1.0f));
                binary.set(x, y, gray.get(x, y) <= threshold ? 1 : 0);
            }
        }
        return binary;
    }

    /** The float box means of the gray, or of its squares, a row at a time. */
    private static BoxMean.FloatRows means(GrayU8 gray, int radius, boolean squared) {
        return new BoxMean.FloatRows(gray.width, gray.height, radius, (y, out) -> {
            for (int x = 0; x < gray.width; x++) {
                float value = gray.get(x, y);
                out[x] = squared ? value * value : value;
            }
        });
    }

    static GrayU8 erode8(GrayU8 binary) {
        GrayU8 out = new GrayU8(binary.width, binary.height);
        int width = binary.width;
        int height = binary.height;
        for (int y = 1; y < height - 1; y++) {
            for (int x = 1; x < width - 1; x++) {
                int sum = binary.get(x, y) + binary.get(x - 1, y) + binary.get(x + 1, y)
                        + binary.get(x - 1, y - 1) + binary.get(x, y - 1) + binary.get(x + 1, y - 1)
                        + binary.get(x - 1, y + 1) + binary.get(x, y + 1) + binary.get(x + 1, y + 1);
                out.set(x, y, sum == 9 ? 1 : 0);
            }
        }
        for (int x = 0; x < width; x++) {
            int top = at(binary, x, 0, 1) + at(binary, x - 1, 0, 1) + at(binary, x + 1, 0, 1)
                    + at(binary, x - 1, 1, 1) + at(binary, x, 1, 1) + at(binary, x + 1, 1, 1);
            out.set(x, 0, top == 6 ? 1 : 0);
            int bottomY = height - 1;
            int bottom = at(binary, x, bottomY, 1) + at(binary, x - 1, bottomY, 1) + at(binary, x + 1, bottomY, 1)
                    + at(binary, x - 1, bottomY - 1, 1) + at(binary, x, bottomY - 1, 1) + at(binary, x + 1, bottomY - 1, 1);
            out.set(x, bottomY, bottom == 6 ? 1 : 0);
        }
        for (int y = 0; y < height; y++) {
            int left = at(binary, 0, y, 1) + at(binary, 1, y, 1) + at(binary, 0, y - 1, 1)
                    + at(binary, 1, y - 1, 1) + at(binary, 0, y + 1, 1) + at(binary, 1, y + 1, 1);
            out.set(0, y, left == 6 ? 1 : 0);
            int rightX = width - 1;
            int right = at(binary, rightX - 1, y, 1) + at(binary, rightX, y, 1) + at(binary, rightX - 1, y - 1, 1)
                    + at(binary, rightX, y - 1, 1) + at(binary, rightX - 1, y + 1, 1) + at(binary, rightX, y + 1, 1);
            out.set(rightX, y, right == 6 ? 1 : 0);
        }
        return out;
    }

    static GrayU8 dilate8(GrayU8 binary) {
        GrayU8 out = new GrayU8(binary.width, binary.height);
        int width = binary.width;
        int height = binary.height;
        for (int y = 1; y < height - 1; y++) {
            for (int x = 1; x < width - 1; x++) {
                int sum = binary.get(x, y) + binary.get(x - 1, y) + binary.get(x + 1, y)
                        + binary.get(x - 1, y - 1) + binary.get(x, y - 1) + binary.get(x + 1, y - 1)
                        + binary.get(x - 1, y + 1) + binary.get(x, y + 1) + binary.get(x + 1, y + 1);
                out.set(x, y, sum > 0 ? 1 : 0);
            }
        }
        for (int x = 0; x < width; x++) {
            int top = at(binary, x, 0, 0) + at(binary, x - 1, 0, 0) + at(binary, x + 1, 0, 0)
                    + at(binary, x - 1, 1, 0) + at(binary, x, 1, 0) + at(binary, x + 1, 1, 0);
            out.set(x, 0, top > 0 ? 1 : 0);
            int bottomY = height - 1;
            int bottom = at(binary, x, bottomY, 0) + at(binary, x - 1, bottomY, 0) + at(binary, x + 1, bottomY, 0)
                    + at(binary, x - 1, bottomY - 1, 0) + at(binary, x, bottomY - 1, 0) + at(binary, x + 1, bottomY - 1, 0);
            out.set(x, bottomY, bottom > 0 ? 1 : 0);
        }
        for (int y = 0; y < height; y++) {
            int left = at(binary, 0, y, 0) + at(binary, 1, y, 0) + at(binary, 0, y - 1, 0)
                    + at(binary, 1, y - 1, 0) + at(binary, 0, y + 1, 0) + at(binary, 1, y + 1, 0);
            out.set(0, y, left > 0 ? 1 : 0);
            int rightX = width - 1;
            int right = at(binary, rightX - 1, y, 0) + at(binary, rightX, y, 0) + at(binary, rightX - 1, y - 1, 0)
                    + at(binary, rightX, y - 1, 0) + at(binary, rightX - 1, y + 1, 0) + at(binary, rightX, y + 1, 0);
            out.set(rightX, y, right > 0 ? 1 : 0);
        }
        return out;
    }

    static GrayU8 removePointNoise(GrayU8 binary) {
        GrayU8 out = new GrayU8(binary.width, binary.height);
        int width = binary.width;
        int height = binary.height;
        for (int y = 1; y < height - 1; y++) {
            for (int x = 1; x < width - 1; x++) {
                int total = binary.get(x - 1, y) + binary.get(x + 1, y)
                        + binary.get(x - 1, y - 1) + binary.get(x, y - 1) + binary.get(x + 1, y - 1)
                        + binary.get(x - 1, y + 1) + binary.get(x, y + 1) + binary.get(x + 1, y + 1);
                if (total < 2) {
                    out.set(x, y, 0);
                } else if (total > 6) {
                    out.set(x, y, 1);
                } else {
                    out.set(x, y, binary.get(x, y));
                }
            }
        }
        for (int x = 0; x < width; x++) {
            int top = at(binary, x - 1, 0, 0) + at(binary, x + 1, 0, 0)
                    + at(binary, x - 1, 1, 0) + at(binary, x, 1, 0) + at(binary, x + 1, 1, 0);
            out.set(x, 0, top < 2 ? 0 : binary.get(x, 0));
            int bottomY = height - 1;
            int bottom = at(binary, x - 1, bottomY, 0) + at(binary, x + 1, bottomY, 0)
                    + at(binary, x - 1, bottomY - 1, 0) + at(binary, x, bottomY - 1, 0) + at(binary, x + 1, bottomY - 1, 0);
            out.set(x, bottomY, bottom < 2 ? 0 : binary.get(x, bottomY));
        }
        for (int y = 0; y < height; y++) {
            int left = at(binary, 1, y, 0) + at(binary, 0, y - 1, 0)
                    + at(binary, 1, y - 1, 0) + at(binary, 0, y + 1, 0) + at(binary, 1, y + 1, 0);
            out.set(0, y, left < 2 ? 0 : binary.get(0, y));
            int rightX = width - 1;
            int right = at(binary, rightX - 1, y, 0) + at(binary, rightX - 1, y - 1, 0)
                    + at(binary, rightX, y - 1, 0) + at(binary, rightX - 1, y + 1, 0) + at(binary, rightX, y + 1, 0);
            out.set(rightX, y, right < 2 ? 0 : binary.get(rightX, y));
        }
        return out;
    }

    /** For each mean, the largest gray at most {@link #MEAN_SCALE} times it, or -1. */
    private static int[] largestBelowScaledMean() {
        int[] largest = new int[256];
        for (int m = 0; m < 256; m++) {
            float threshold = m * MEAN_SCALE;
            int g = -1;
            while (g < 255 && g + 1 <= threshold) {
                g++;
            }
            largest[m] = g;
        }
        return largest;
    }

    private static GrayU8 thresholdDown(GrayU8 gray, int threshold) {
        GrayU8 binary = new GrayU8(gray.width, gray.height);
        for (int y = 0; y < gray.height; y++) {
            for (int x = 0; x < gray.width; x++) {
                binary.set(x, y, gray.get(x, y) <= threshold ? 1 : 0);
            }
        }
        return binary;
    }

    private static int at(GrayU8 image, int x, int y, int outside) {
        if (x < 0 || y < 0 || x >= image.width || y >= image.height) {
            return outside;
        }
        return image.get(x, y);
    }

}
