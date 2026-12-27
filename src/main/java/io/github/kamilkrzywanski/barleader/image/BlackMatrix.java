/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.image;

/**
 * A binarized image, black is set, 64 pixels a word with the first pixel lowest, as ZXing's
 * {@code BitMatrix} keeps 32. A boolean a pixel, as zxing-cpp keeps a byte, took 20 MB a matrix at
 * 20 megapixels, and a read held one for the frame and one for each variant it read at once; this
 * takes 2.5. The bits past the width of a row are 0.
 */
public final class BlackMatrix {
    private final int width;
    private final int height;
    private final int stride;
    private final long[] words;

    BlackMatrix(int width, int height) {
        this.width = width;
        this.height = height;
        this.stride = (width + 63) >>> 6;
        this.words = new long[stride * height];
    }

    /**
     * A matrix of {@code rows}, {@code true} for black, or null when they are not a rectangle of at
     * least one pixel: for symbols drawn or read as rows of booleans.
     */
    public static BlackMatrix of(boolean[][] rows) {
        if (rows == null || rows.length == 0 || rows[0] == null || rows[0].length == 0) {
            return null;
        }
        int width = rows[0].length;
        BlackMatrix matrix = new BlackMatrix(width, rows.length);
        for (int y = 0; y < rows.length; y++) {
            if (rows[y] == null || rows[y].length != width) {
                return null;
            }
            matrix.setRow(y, rows[y]);
        }
        return matrix;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public boolean get(int x, int y) {
        return (words[y * stride + (x >>> 6)] >>> x & 1L) != 0;
    }

    void set(int x, int y) {
        words[y * stride + (x >>> 6)] |= 1L << x;
    }

    /** ORs an eight-pixel mask into row {@code y}, lowest bit at {@code x}. All eight pixels fit in the row. */
    void setEightBits(int x, int y, long bits) {
        int at = y * stride + (x >>> 6);
        int shift = x & 63;
        words[at] |= bits << shift;
        // Only the last, overlapping block can straddle two words.
        if (shift > Long.SIZE - Byte.SIZE) {
            words[at + 1] |= bits >>> (64 - shift);
        }
    }

    /** A white matrix, which {@link #setRow} fills before any reader is given it. */
    public static BlackMatrix blank(int width, int height) {
        return new BlackMatrix(width, height);
    }

    /** Row {@code y} from {@code row}, one boolean a pixel: for a matrix no reader has been given yet. */
    public void setRow(int y, boolean[] row) {
        int base = y * stride;
        for (int w = 0; w < stride; w++) {
            long word = 0;
            int from = w << 6;
            for (int x = Math.min(width, from + 64) - 1; x >= from; x--) {
                word = word << 1 | (row[x] ? 1L : 0L);
            }
            words[base + w] = word;
        }
    }

    /** Copies row {@code y} into {@code out}, from {@code offset}, one boolean a pixel. */
    public void copyRow(int y, boolean[] out, int offset) {
        int base = y * stride;
        for (int w = 0; w < stride; w++) {
            long word = words[base + w];
            int from = w << 6;
            int to = Math.min(width, from + 64);
            for (int x = from; x < to; x++, word >>>= 1) {
                out[offset + x] = (word & 1L) != 0;
            }
        }
    }

    /** Row {@code y}, a new array of one boolean a pixel. */
    public boolean[] row(int y) {
        boolean[] row = new boolean[width];
        copyRow(y, row, 0);
        return row;
    }

    /** Column {@code x}, a new array of one boolean a pixel from the top. */
    public boolean[] column(int x) {
        boolean[] column = new boolean[height];
        copyColumn(x, column);
        return column;
    }

    /** Column {@code x} into the first {@code height} of {@code out}, from the top. */
    public void copyColumn(int x, boolean[] out) {
        int word = x >>> 6;
        for (int y = 0; y < height; y++) {
            out[y] = (words[y * stride + word] >>> x & 1L) != 0;
        }
    }

    /**
     * Every row, new arrays of one boolean a pixel, for the readers of the formats outside the defaults,
     * DataBar, MaxiCode, the postal codes and the DX film edge, which take rows of booleans: the matrix
     * keeps none, so a read that does not ask for them holds a bit a pixel.
     */
    public boolean[][] toRows() {
        boolean[][] rows = new boolean[height][];
        for (int y = 0; y < height; y++) {
            rows[y] = row(y);
        }
        return rows;
    }

    /** The matrix turned by 90 degrees counter-clockwise: the pixel at (x, y) goes to (y, width - 1 - x). */
    public BlackMatrix turnedLeft() {
        BlackMatrix turned = new BlackMatrix(height, width);
        for (int y = 0; y < height; y++) {
            int base = y * stride;
            for (int w = 0; w < stride; w++) {
                long word = words[base + w];
                while (word != 0) {
                    int x = (w << 6) + Long.numberOfTrailingZeros(word);
                    turned.set(y, width - 1 - x);
                    word &= word - 1;
                }
            }
        }
        return turned;
    }

    /** The matrix turned by 180 degrees: the pixel at (x, y) goes to (width - 1 - x, height - 1 - y). */
    public BlackMatrix turnedAround() {
        BlackMatrix turned = new BlackMatrix(width, height);
        // A row read backwards is its words in the other order, each with its bits reversed, moved down by
        // the bits past the width of the last word.
        int pad = (stride << 6) - width;
        for (int y = 0; y < height; y++) {
            int from = y * stride;
            int to = (height - 1 - y) * stride;
            for (int w = 0; w < stride; w++) {
                long high = Long.reverse(words[from + stride - 1 - w]);
                long low = w + 1 < stride ? Long.reverse(words[from + stride - 2 - w]) : 0;
                turned.words[to + w] = pad == 0 ? high : high >>> pad | low << (64 - pad);
            }
        }
        return turned;
    }

    /** The words a row holds: 64 pixels a word. */
    public int stride() {
        return stride;
    }

    /** The words themselves, row after row, shared by every reader of the attempt: not to be changed. */
    public long[] words() {
        return words;
    }
}
