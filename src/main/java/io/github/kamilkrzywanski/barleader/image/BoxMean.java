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

    /** Fills {@code out} with row {@code y} of the values a float box mean is taken of. */
    public interface FloatSource {
        void row(int y, float[] out);
    }

    /**
     * The float box mean of a frame of {@code width} by {@code height} values, the window {@code radius} each way,
     * no rounding between the passes, a row at a time from the top ({@link #next}): Sauvola takes the mean of the
     * gray and of its squares, and two frames of floats for each, 80 MB a frame at 20 megapixels, set the peak of
     * aggressive mode. Only the means along the rows the window down covers are kept, and each sum is taken in the
     * order the two passes took it, so every mean is the float they gave: the rows at the top add one row more each
     * time, the rows inside take one row off and add one, and the rows at the bottom start from their own sum and
     * take one row off each time. A window taller than the frame sums each column afresh.
     */
    public static final class FloatRows {
        private final int width;
        private final int height;
        private final int offset;
        private final int length;
        private final FloatSource source;
        private final float[] in;
        private final float[][] ring;
        private final float[] totals;
        private final float[] out;
        private int computed;
        private int y;

        public FloatRows(int width, int height, int radius, FloatSource source) {
            if (radius <= 0) {
                throw new IllegalArgumentException("radius must be > 0");
            }
            this.width = width;
            this.height = height;
            this.offset = radius;
            this.length = radius * 2 + 1;
            this.source = source;
            this.in = new float[width];
            this.ring = new float[length > height ? height : length + 1][];
            this.totals = new float[width];
            this.out = new float[width];
        }

        /** The means of the next row, in an array filled again by the next call. */
        public float[] next() {
            int row = y++;
            if (length > height) {
                // as direct() takes a window taller than the frame: each column summed afresh, top down
                int y0 = Math.max(0, row - offset);
                int y1 = Math.min(height - 1, row + offset);
                for (int x = 0; x < width; x++) {
                    float total = 0.0f;
                    for (int at = y0; at <= y1; at++) {
                        total += across(at)[x];
                    }
                    out[x] = total / (y1 - y0 + 1);
                }
                return out;
            }
            int bottom = height - length + 1;
            if (row < offset) {
                int count = length - offset + row;
                if (row == 0) {
                    System.arraycopy(across(0), 0, totals, 0, width);
                    for (int at = 1; at < count; at++) {
                        add(across(at));
                    }
                } else {
                    add(across(count - 1));
                }
                divide(count);
            } else if (row <= height - 1 - offset) {
                int k = row - offset;
                if (k == 0) {
                    System.arraycopy(across(0), 0, totals, 0, width);
                    for (int at = 1; at < length; at++) {
                        add(across(at));
                    }
                } else {
                    float[] leaving = across(k - 1);
                    float[] entering = across(k - 1 + length);
                    for (int x = 0; x < width; x++) {
                        float total = totals[x] - leaving[x];
                        total += entering[x];
                        totals[x] = total;
                    }
                }
                divide(length);
            } else {
                int start = row - offset;
                if (start == bottom) {
                    System.arraycopy(across(start), 0, totals, 0, width);
                    for (int at = start + 1; at < height; at++) {
                        add(across(at));
                    }
                } else {
                    float[] leaving = across(start - 1);
                    for (int x = 0; x < width; x++) {
                        totals[x] -= leaving[x];
                    }
                }
                divide(height - start);
            }
            return out;
        }

        private void add(float[] row) {
            for (int x = 0; x < width; x++) {
                totals[x] += row[x];
            }
        }

        private void divide(int count) {
            float divisor = count;
            for (int x = 0; x < width; x++) {
                out[x] = totals[x] / divisor;
            }
        }

        /** The means along row {@code at}, computed when first asked for and kept while the window may need them. */
        private float[] across(int at) {
            while (computed <= at) {
                float[] row = ring[computed % ring.length];
                if (row == null) {
                    row = new float[width];
                    ring[computed % ring.length] = row;
                }
                source.row(computed, in);
                horizontal(in, row, width, 1, offset, length);
                computed++;
            }
            return ring[at % ring.length];
        }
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
