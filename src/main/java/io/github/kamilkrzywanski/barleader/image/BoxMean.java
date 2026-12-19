/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.image;

/**
 * Separable box mean. Borders divide by the number of samples that exist, not by the full kernel.
 * The integer path rounds each pass with {@code (sum + count / 2) / count}, matching a horizontal
 * pass followed by a vertical pass. The float path skips that rounding so Sauvola can use it.
 */
public final class BoxMean {
    private BoxMean() {
    }

    public static void mean(GrayU8 input, GrayU8 output, int radius) {
        if (radius <= 0) {
            throw new IllegalArgumentException("radius must be > 0");
        }
        if (output.width != input.width || output.height != input.height) {
            throw new IllegalArgumentException("output shape");
        }
        int width = input.width;
        rows(input, radius, (y, row) -> System.arraycopy(row, 0, output.data, output.startIndex + y * output.stride, width));
    }

    /** Takes the rows of a box mean one at a time, top to bottom; {@code row} holds row {@code y} and is filled again for the next. */
    public interface Rows {
        void row(int y, byte[] row);
    }

    /**
     * The means {@link #mean} gives, row by row from the top, without a frame of the means along the rows:
     * those of the rows the window down covers are kept, 2 × radius + 2 of them, and their sums down each
     * column. Each mean is {@code (sum + count / 2) / count} over the samples of its window that exist, along
     * the row and then down the column, as the two passes gave it; a frame of 20 megapixels needed a second
     * frame of 20 MB for them.
     */
    public static void rows(GrayU8 input, int radius, Rows sink) {
        if (radius <= 0) {
            throw new IllegalArgumentException("radius must be > 0");
        }
        int width = input.width;
        int height = input.height;
        int length = radius * 2 + 1;
        long reciprocal = length < RECIPROCAL_LIMIT ? reciprocal(length) : 0;
        int ring = Math.min(height, length + 1);
        byte[] across = new byte[ring * width];
        int[] totals = new int[width];
        byte[] out = new byte[width];
        int added = 0;
        int removed = 0;
        for (int y = 0; y < height; y++) {
            int last = Math.min(height - 1, y + radius);
            for (; added <= last; added++) {
                int at = (added % ring) * width;
                horizontalRow(input, added, across, at, radius, length, reciprocal);
                for (int x = 0; x < width; x++) {
                    totals[x] += across[at + x] & 0xFF;
                }
            }
            int first = Math.max(0, y - radius);
            for (; removed < first; removed++) {
                int at = (removed % ring) * width;
                for (int x = 0; x < width; x++) {
                    totals[x] -= across[at + x] & 0xFF;
                }
            }
            int count = last - first + 1;
            if (count == length && reciprocal != 0) {
                for (int x = 0; x < width; x++) {
                    out[x] = (byte) (((totals[x] + length / 2) * reciprocal) >>> 32);
                }
            } else {
                int half = count / 2;
                for (int x = 0; x < width; x++) {
                    out[x] = (byte) ((totals[x] + half) / count);
                }
            }
            sink.row(y, out);
        }
    }

    /** The means along row {@code y} of {@code input} into {@code out} from {@code at}, over the samples of each window that exist. */
    private static void horizontalRow(GrayU8 input, int y, byte[] out, int at, int radius, int length, long reciprocal) {
        byte[] in = input.data;
        int from = input.startIndex + y * input.stride;
        int width = input.width;
        int total = 0;
        for (int x = 0, right = Math.min(width - 1, radius); x <= right; x++) {
            total += in[from + x] & 0xFF;
        }
        if (width >= length && reciprocal != 0) {
            // The window lies inside the row from x = radius to width - 1 - radius, its count the length.
            int x = 0;
            for (; x < radius; x++) {
                int count = x + radius + 1;
                out[at + x] = (byte) ((total + count / 2) / count);
                total += in[from + x + radius + 1] & 0xFF;
            }
            int half = length / 2;
            for (int end = width - 1 - radius; x <= end; x++) {
                out[at + x] = (byte) (((total + half) * reciprocal) >>> 32);
                if (x + radius + 1 < width) {
                    total += in[from + x + radius + 1] & 0xFF;
                }
                total -= in[from + x - radius] & 0xFF;
            }
            for (; x < width; x++) {
                int count = width - x + radius;
                out[at + x] = (byte) ((total + count / 2) / count);
                total -= in[from + x - radius] & 0xFF;
            }
            return;
        }
        for (int x = 0; x < width; x++) {
            int low = x - radius;
            int high = x + radius;
            int count = Math.min(width - 1, high) - Math.max(0, low) + 1;
            out[at + x] = (byte) (count == length && reciprocal != 0
                    ? ((total + length / 2) * reciprocal) >>> 32
                    : (total + count / 2) / count);
            if (high + 1 < width) {
                total += in[from + high + 1] & 0xFF;
            }
            if (low >= 0) {
                total -= in[from + low] & 0xFF;
            }
        }
    }

    /** Float box mean, same window, no intermediate rounding. */
    public static float[] meanFloat(GrayU8 input, int radius) {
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

    /** Float box mean of values that do not fit in a byte, such as squared samples. */
    public static float[] meanFloat(float[] src, int width, int height, int radius) {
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

    /**
     * The multiplier that divides by {@code divisor} as {@code (n * reciprocal(divisor)) >>> 32}.
     * It is {@code 2^32 / divisor} rounded up, too large by {@code e < divisor} parts in {@code 2^32},
     * so for {@code n = q * divisor + r} the product is {@code q + (r + n * e / 2^32) / divisor} times
     * {@code 2^32}, and its floor is {@code q} while {@code n * e < 2^32}: a sum of a window of bytes
     * with half the window added, {@code n < 256 * divisor}, keeps that for every divisor below
     * {@link #RECIPROCAL_LIMIT}; a wider window, far wider than a frame's, is divided plainly, to
     * the same means. The variable divisor took most of a pass.
     */
    static long reciprocal(int divisor) {
        return (1L << 32) / divisor + 1;
    }

    /** The window from which {@link #reciprocal} no longer divides exactly. */
    static final int RECIPROCAL_LIMIT = 4096;

    private static void horizontal(float[] input, float[] output, int width, int height, int offset, int length) {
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

    private static void vertical(float[] input, float[] output, int width, int height, int offset, int length) {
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

    private static void direct(float[] input, float[] output, int width, int height, int radius, boolean horizontal) {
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
}
