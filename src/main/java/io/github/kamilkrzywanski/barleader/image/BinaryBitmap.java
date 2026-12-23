/*
 * Copyright 2009 ZXing authors
 * Copyright 2016 Nu-book Inc.
 * Copyright 2016 ZXing authors
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.image;

/**
 * One luminance image and its binarization, for one attempt and one thread. A row for the linear
 * readers is always thresholded on its own histogram and sharpened; the matrix for the 2D readers
 * comes from the hybrid local threshold, or from one global histogram.
 *
 * <p>The thresholds are those of ZXing's {@code GlobalHistogramBinarizer} and
 * {@code HybridBinarizer} (Apache License 2.0, the ZXing authors), bit for bit, which zxing-cpp
 * ports as well. Where ZXing throws {@code NotFoundException} for too little contrast, this
 * returns null.
 */
public final class BinaryBitmap {
    private static final int LUMINANCE_BITS = 5;
    private static final int LUMINANCE_SHIFT = 8 - LUMINANCE_BITS;
    private static final int LUMINANCE_BUCKETS = 1 << LUMINANCE_BITS;

    private static final int BLOCK_SIZE_POWER = 3;
    private static final int BLOCK_SIZE = 1 << BLOCK_SIZE_POWER;
    private static final int BLOCK_SIZE_MASK = BLOCK_SIZE - 1;
    private static final int MINIMUM_DIMENSION = BLOCK_SIZE * 5;
    private static final int MIN_DYNAMIC_RANGE = 24;

    private final GrayLuminanceSource source;
    private final boolean hybrid;
    private final int[] buckets = new int[LUMINANCE_BUCKETS];
    /** The histogram of the odd pixels of a row in {@link #blackPoint}. */
    private final int[] oddBuckets = new int[LUMINANCE_BUCKETS];
    private byte[] luminances = new byte[0];
    private BlackMatrix matrix;
    private boolean matrixDone;
    /** Rows and run lengths computed once and shared by every linear reader of this attempt. */
    private boolean[][] rows;
    private int[][] runs;
    private int[][] reversedRuns;
    private static final boolean[] FLAT = new boolean[0];
    private static final int[] NO_RUNS = new int[0];
    private int fineScale;
    /** Rows the linear readers may read, or null for every row ({@link #restrictRows}). */
    private boolean[] readable;
    /** The black point of each row as {@link #getBlackRow} estimates it, {@link #UNKNOWN} until then. */
    private int[] blackPoints;
    private static final int UNKNOWN = Integer.MIN_VALUE;
    private int[][] fineRuns;
    /** The runs of one row of {@link #blackRuns} while it is measured. */
    private int[] runScratch = new int[0];
    private int[][] reversedFineRuns;
    /** Runs the bands of the hybrid matrix side by side ({@link #sideBySide}), or null for one after another. */
    private java.util.function.Consumer<java.util.List<Runnable>> runAll;

    private BinaryBitmap(GrayLuminanceSource source, boolean hybrid) {
        this.source = source;
        this.hybrid = hybrid;
    }

    /**
     * Lets the linear readers read only the rows {@code rows} marks, or every row for null: the
     * others look like rows without contrast to {@link #blackRow} and {@link #runs}. The black
     * matrix, which the matrix readers, PDF417 and DataBar read, keeps every row.
     */
    public BinaryBitmap restrictRows(boolean[] rows) {
        if (rows != null && rows.length != source.getHeight()) {
            throw new IllegalArgumentException("one mark a row");
        }
        readable = rows;
        return this;
    }

    /** Local thresholds for the matrix, as ZXing's {@code HybridBinarizer}. */
    public static BinaryBitmap hybrid(GrayLuminanceSource source) {
        return new BinaryBitmap(source, true);
    }

    /** One threshold for the whole matrix, as ZXing's {@code GlobalHistogramBinarizer}. */
    public static BinaryBitmap global(GrayLuminanceSource source) {
        return new BinaryBitmap(source, false);
    }

    public int getWidth() {
        return source.getWidth();
    }

    public int getHeight() {
        return source.getHeight();
    }

    /**
     * Row {@code y}, thresholded on its own histogram after a -1 4 -1 sharpening; the first and
     * last pixel stay white. {@code reuse} is filled when it has the right length. Null when the row
     * has too little contrast.
     */
    public boolean[] getBlackRow(int y, boolean[] reuse) {
        int width = source.getWidth();
        boolean[] row = reuse != null && reuse.length == width ? reuse : new boolean[width];
        java.util.Arrays.fill(row, false);
        initArrays(width);
        byte[] local = source.getRow(y, luminances);
        int blackPoint = blackPoint(y, local, width);
        if (blackPoint < 0) {
            return null;
        }
        if (width < 3) {
            for (int x = 0; x < width; x++) {
                if ((local[x] & 0xff) < blackPoint) {
                    row[x] = true;
                }
            }
        } else {
            int left = local[0] & 0xff;
            int center = local[1] & 0xff;
            for (int x = 1; x < width - 1; x++) {
                int right = local[x + 1] & 0xff;
                if (((center * 4) - left - right) / 2 < blackPoint) {
                    row[x] = true;
                }
                left = center;
                center = right;
            }
        }
        return row;
    }

    /**
     * {@link #getBlackRow} of row {@code y}, computed once. Shared: callers do not change it. Null
     * when the row has too little contrast.
     */
    public boolean[] blackRow(int y) {
        if (readable != null && !readable[y]) {
            return null;
        }
        if (rows == null) {
            rows = new boolean[source.getHeight()][];
        }
        boolean[] row = rows[y];
        if (row == null) {
            row = getBlackRow(y, null);
            rows[y] = row == null ? FLAT : row;
        }
        return row == FLAT ? null : row;
    }

    /**
     * The run lengths of {@link #blackRow} as {@code OneDRow.runs} has them, white first, or of the
     * row read from right to left, which is the same runs backwards: both ends are white runs, empty
     * when the row starts or ends black. zxing-cpp's {@code ODReader} also makes the pattern row once
     * for all linear readers. Shared; null when the row has too little contrast.
     */
    public int[] runs(int y, boolean reversed) {
        if (runs == null) {
            runs = new int[source.getHeight()][];
            reversedRuns = new int[source.getHeight()][];
        }
        int[][] cache = reversed ? reversedRuns : runs;
        int[] cached = cache[y];
        if (cached == NO_RUNS) {
            return null;
        }
        if (cached == null) {
            int[] forward = runs[y];
            if (forward == null) {
                if (readable != null && !readable[y]) {
                    return null;
                }
                forward = blackRuns(y);
                runs[y] = forward == null ? NO_RUNS : forward;
            }
            if (forward == null || forward == NO_RUNS) {
                return null;
            }
            if (reversed) {
                int[] backward = new int[forward.length];
                for (int i = 0; i < forward.length; i++) {
                    backward[i] = forward[forward.length - 1 - i];
                }
                reversedRuns[y] = backward;
                cached = backward;
            } else {
                cached = forward;
            }
        }
        return cached;
    }

    /**
     * {@link #runs(int, boolean)} for {@code scale} 1, otherwise the same row with its edges in
     * {@code 1 / scale} pixel, as {@link #fineRuns} has them. Shared; null when the row has too
     * little contrast.
     */
    public int[] runs(int y, boolean reversed, int scale) {
        if (scale == 1) {
            return runs(y, reversed);
        }
        if (readable != null && !readable[y]) {
            return null;
        }
        if (fineRuns == null || fineScale != scale) {
            fineRuns = new int[source.getHeight()][];
            reversedFineRuns = new int[source.getHeight()][];
            fineScale = scale;
        }
        int[] forward = fineRuns[y];
        if (forward == null) {
            forward = fineRuns(y, scale);
            fineRuns[y] = forward == null ? NO_RUNS : forward;
        }
        if (forward == null || forward == NO_RUNS) {
            return null;
        }
        if (!reversed) {
            return forward;
        }
        int[] backward = reversedFineRuns[y];
        if (backward == null) {
            backward = new int[forward.length];
            for (int i = 0; i < forward.length; i++) {
                backward[i] = forward[forward.length - 1 - i];
            }
            reversedFineRuns[y] = backward;
        }
        return backward;
    }

    /**
     * {@link #runLengths} of {@link #getBlackRow}, measured on the luminances in one pass, without
     * the row of booleans. Null when the row has too little contrast.
     */
    private int[] blackRuns(int y) {
        int width = source.getWidth();
        initArrays(width);
        byte[] local = source.getRow(y, luminances);
        int blackPoint = blackPoint(y, local, width);
        if (blackPoint < 0) {
            return null;
        }
        if (width == 0) {
            return new int[]{0};
        }
        if (runScratch.length < width + 2) {
            runScratch = new int[width + 2];
        }
        int[] out = runScratch;
        int count = 0;
        // As getBlackRow: below 3 pixels the plain luminance, otherwise the sharpened one, with the
        // first and the last pixel white.
        boolean color = width < 3 && (local[0] & 0xff) < blackPoint;
        if (color) {
            out[count++] = 0;
        }
        int start = 0;
        int left = local[0] & 0xff;
        int center = width > 1 ? local[1] & 0xff : 0;
        for (int x = 1; x < width; x++) {
            boolean black;
            if (width < 3) {
                black = (local[x] & 0xff) < blackPoint;
            } else if (x == width - 1) {
                black = false;
            } else {
                int right = local[x + 1] & 0xff;
                black = ((center * 4) - left - right) / 2 < blackPoint;
                left = center;
                center = right;
            }
            if (black != color) {
                out[count++] = x - start;
                start = x;
                color = black;
            }
        }
        out[count++] = width - start;
        if (color) {
            out[count++] = 0;
        }
        return java.util.Arrays.copyOf(out, count);
    }

    /**
     * The runs of {@link #runs} with each edge where the sharpened row, linearly interpolated between
     * pixel centres, crosses the black point, in units of {@code 1 / scale} pixel. Where a module is
     * under two pixels, a whole-pixel edge is off by a third of a module or more, which is enough for
     * the edge-to-edge widths of Code 128 or the digit widths of EAN to round to another symbol. The row starts and ends white,
     * as {@link #getBlackRow} leaves its first and last pixel. Null when the row has too little contrast.
     */
    private int[] fineRuns(int y, int scale) {
        int width = source.getWidth();
        if (width < 3) {
            return null;
        }
        // The edges lie on the pixels where the plain runs change colour: there the sharpened value,
        // half of an integer, crosses the black point exactly when the integer crosses twice the
        // black point, as the black point is at least one bucket above 0 and the plain runs halve
        // the integer toward 0. Only the edges need the values, as a fraction.
        int[] plain = runs(y, false);
        if (plain == null) {
            return null;
        }
        int blackPoint = blackPoints[y];
        byte[] local = source.getRow(y, luminances);
        int[] runs = new int[plain.length];
        int count = 0;
        int previous = 0;
        int x = 0;
        for (int i = 0; i < plain.length - 1; i++) {
            x += plain[i];
            // between the centres of pixels x - 1 and x, or at the left edge of a forced white or black end pixel
            float at;
            if (x == 1 || x == width - 1) {
                at = x;
            } else {
                int value = (local[x] & 0xff) * 4 - (local[x - 1] & 0xff) - (local[x + 1] & 0xff);
                int before = (local[x - 1] & 0xff) * 4 - (local[x - 2] & 0xff) - (local[x] & 0xff);
                at = x - 0.5f + (blackPoint - before / 2f) / (value / 2f - before / 2f);
            }
            int position = Math.max(previous + 1, Math.round(at * scale));
            runs[count++] = position - previous;
            previous = position;
        }
        runs[count] = Math.max(1, width * scale - previous);
        return runs;
    }

    /**
     * The black point of row {@code y}, whose luminances are {@code local}, from the histogram of
     * the row, or -1 when it has too little contrast; estimated once a row, as the plain and the
     * fine runs of a row threshold it alike.
     */
    private int blackPoint(int y, byte[] local, int width) {
        if (blackPoints == null) {
            blackPoints = new int[source.getHeight()];
            java.util.Arrays.fill(blackPoints, UNKNOWN);
        }
        int cached = blackPoints[y];
        if (cached != UNKNOWN) {
            return cached;
        }
        int[] localBuckets = buckets;
        int[] odd = oddBuckets;
        java.util.Arrays.fill(localBuckets, 0);
        java.util.Arrays.fill(odd, 0);
        // The even and the odd pixels counted apart, so that along a stretch of one shade a count
        // does not wait for the one before.
        int x = 0;
        for (; x + 1 < width; x += 2) {
            localBuckets[(local[x] & 0xff) >> LUMINANCE_SHIFT]++;
            odd[(local[x + 1] & 0xff) >> LUMINANCE_SHIFT]++;
        }
        if (x < width) {
            localBuckets[(local[x] & 0xff) >> LUMINANCE_SHIFT]++;
        }
        for (int bucket = 0; bucket < LUMINANCE_BUCKETS; bucket++) {
            localBuckets[bucket] += odd[bucket];
        }
        int blackPoint = estimateBlackPoint(localBuckets);
        blackPoints[y] = blackPoint < 0 ? -1 : blackPoint;
        return blackPoints[y];
    }

    /**
     * The run lengths of a row, {@code true} black: a white run first, zero-width when the row starts
     * black, and a zero-width white run after a last black one.
     */
    public static int[] runLengths(boolean[] black) {
        int[] out = new int[black.length + 2];
        return java.util.Arrays.copyOf(out, runLengths(black, out));
    }

    /**
     * {@link #runLengths(boolean[])} into {@code out}, at least two longer than the row, for a caller that
     * takes many rows: the number of runs.
     */
    public static int runLengths(boolean[] black, int[] out) {
        if (black.length == 0) {
            out[0] = 0;
            return 1;
        }
        int count = 0;
        if (black[0]) {
            out[count++] = 0;
        }
        int cursor = 0;
        while (cursor < black.length) {
            boolean color = black[cursor];
            int start = cursor;
            while (cursor < black.length && black[cursor] == color) {
                cursor++;
            }
            out[count++] = cursor - start;
        }
        if (black[black.length - 1]) {
            out[count++] = 0;
        }
        return count;
    }

    /**
     * This bitmap, whose hybrid matrix is built in bands of blocks that {@code runAll} runs side by
     * side, the same matrix: for an attempt nothing else runs beside.
     */
    public BinaryBitmap sideBySide(java.util.function.Consumer<java.util.List<Runnable>> runAll) {
        this.runAll = runAll;
        return this;
    }

    /** The binarized image, computed once. Null when a global threshold finds too little contrast. */
    public BlackMatrix getBlackMatrix() {
        if (!matrixDone) {
            int width = source.getWidth();
            int height = source.getHeight();
            matrix = hybrid && width >= MINIMUM_DIMENSION && height >= MINIMUM_DIMENSION ? hybridMatrix() : globalMatrix();
            matrixDone = true;
        }
        return matrix;
    }

    private BlackMatrix globalMatrix() {
        int width = source.getWidth();
        int height = source.getHeight();
        // A histogram of four rows, as ZXing samples it; the whole image is read only when it works.
        initArrays(width);
        int[] localBuckets = buckets;
        for (int y = 1; y < 5; y++) {
            int row = height * y / 5;
            byte[] local = source.getRow(row, luminances);
            int right = (width * 4) / 5;
            for (int x = width / 5; x < right; x++) {
                localBuckets[(local[x] & 0xff) >> LUMINANCE_SHIFT]++;
            }
        }
        int blackPoint = estimateBlackPoint(localBuckets);
        if (blackPoint < 0) {
            return null;
        }
        BlackMatrix out = new BlackMatrix(width, height);
        byte[] local = source.getMatrix();
        long[] words = out.words();
        int stride = out.stride();
        for (int y = 0; y < height; y++) {
            int offset = y * width;
            for (int w = 0; w < stride; w++) {
                long word = 0;
                int from = w << 6;
                for (int x = Math.min(width, from + 64) - 1; x >= from; x--) {
                    word = word << 1 | ((local[offset + x] & 0xff) < blackPoint ? 1L : 0L);
                }
                words[y * stride + w] = word;
            }
        }
        return out;
    }

    private BlackMatrix hybridMatrix() {
        int width = source.getWidth();
        int height = source.getHeight();
        byte[] local = source.getMatrix();
        int subWidth = width >> BLOCK_SIZE_POWER;
        if ((width & BLOCK_SIZE_MASK) != 0) {
            subWidth++;
        }
        int subHeight = height >> BLOCK_SIZE_POWER;
        if ((height & BLOCK_SIZE_MASK) != 0) {
            subHeight++;
        }
        if (runAll != null) {
            return hybridMatrixInBands(local, subWidth, subHeight, width, height);
        }
        short[][] blackPoints = calculateBlackPoints(local, subWidth, subHeight, width, height);
        BlackMatrix out = new BlackMatrix(width, height);
        calculateThresholdForBlock(local, subWidth, subHeight, width, height, blackPoints, out);
        return out;
    }

    /**
     * {@link #hybridMatrix} with the blocks measured and thresholded in bands of block rows side by
     * side. A flat block takes its black point from the blocks above and to its left, so those are
     * settled in a second pass in the order {@link #calculateBlackPoints} goes; the last two block
     * rows, which overlap when the height is not a multiple of the block, stay in one band.
     */
    private BlackMatrix hybridMatrixInBands(byte[] local, int subWidth, int subHeight, int width, int height) {
        int bands = Math.max(1, Math.min(BLOCK_BANDS, subHeight / BLOCK_BAND_ROWS));
        int[] edges = new int[bands + 1];
        for (int band = 1; band < bands; band++) {
            edges[band] = Math.min(subHeight - 2, (int) ((long) subHeight * band / bands));
        }
        edges[bands] = subHeight;
        short[][] blackPoints = new short[subHeight][subWidth];
        java.util.List<Runnable> measured = new java.util.ArrayList<>(bands);
        for (int band = 0; band < bands; band++) {
            int from = edges[band];
            int to = edges[band + 1];
            measured.add(() -> blockAverages(local, subWidth, width, height, from, to, blackPoints));
        }
        runAll.accept(measured);
        settleFlatBlocks(blackPoints, subWidth, subHeight);
        BlackMatrix out = new BlackMatrix(width, height);
        java.util.List<Runnable> thresholded = new java.util.ArrayList<>(bands);
        for (int band = 0; band < bands; band++) {
            int from = edges[band];
            int to = edges[band + 1];
            thresholded.add(() -> thresholdBlocks(local, subWidth, subHeight, width, height, blackPoints, out, from, to));
        }
        runAll.accept(thresholded);
        return out;
    }

    /** Bands {@link #hybridMatrixInBands} cuts the block rows into at most, and the block rows a band holds at least. */
    private static final int BLOCK_BANDS = 8;
    private static final int BLOCK_BAND_ROWS = 8;

    /**
     * The first pass of {@link #calculateBlackPoints} on block rows {@code from} to {@code to}: the
     * average of a block with contrast, or {@code -1 - min} of a flat one, which {@link #settleFlatBlocks} settles.
     * Both states fit in a signed short (-256 to 255). Sums and neighbour averages stay in ints.
     */
    private static void blockAverages(byte[] luminances, int subWidth, int width, int height, int from, int to, short[][] blackPoints) {
        int maxYOffset = height - BLOCK_SIZE;
        int maxXOffset = width - BLOCK_SIZE;
        for (int y = from; y < to; y++) {
            int yoffset = y << BLOCK_SIZE_POWER;
            if (yoffset > maxYOffset) {
                yoffset = maxYOffset;
            }
            for (int x = 0; x < subWidth; x++) {
                int xoffset = x << BLOCK_SIZE_POWER;
                if (xoffset > maxXOffset) {
                    xoffset = maxXOffset;
                }
                int sum = 0;
                int min = 0xFF;
                int max = 0;
                for (int yy = 0, offset = yoffset * width + xoffset; yy < BLOCK_SIZE; yy++, offset += width) {
                    for (int xx = 0; xx < BLOCK_SIZE; xx++) {
                        int pixel = luminances[offset + xx] & 0xFF;
                        sum += pixel;
                        if (pixel < min) {
                            min = pixel;
                        }
                        if (pixel > max) {
                            max = pixel;
                        }
                    }
                    if (max - min > MIN_DYNAMIC_RANGE) {
                        for (yy++, offset += width; yy < BLOCK_SIZE; yy++, offset += width) {
                            for (int xx = 0; xx < BLOCK_SIZE; xx++) {
                                sum += luminances[offset + xx] & 0xFF;
                            }
                        }
                    }
                }
                blackPoints[y][x] = (short) (max - min <= MIN_DYNAMIC_RANGE ? -1 - min : sum >> (BLOCK_SIZE_POWER * 2));
            }
        }
    }

    /** The second pass of {@link #calculateBlackPoints}: each flat block, in its order, from its settled neighbours. */
    private static void settleFlatBlocks(short[][] blackPoints, int subWidth, int subHeight) {
        for (int y = 0; y < subHeight; y++) {
            for (int x = 0; x < subWidth; x++) {
                int value = blackPoints[y][x];
                if (value >= 0) {
                    continue;
                }
                int min = -1 - value;
                int average = min / 2;
                if (y > 0 && x > 0) {
                    int averageNeighborBlackPoint =
                            (blackPoints[y - 1][x] + (2 * blackPoints[y][x - 1]) + blackPoints[y - 1][x - 1]) / 4;
                    if (min < averageNeighborBlackPoint) {
                        average = averageNeighborBlackPoint;
                    }
                }
                blackPoints[y][x] = (short) average;
            }
        }
    }

    /** {@link #calculateThresholdForBlock} on block rows {@code from} to {@code to}. */
    private static void thresholdBlocks(byte[] luminances, int subWidth, int subHeight, int width, int height,
                                        short[][] blackPoints, BlackMatrix out, int from, int to) {
        int maxYOffset = height - BLOCK_SIZE;
        int maxXOffset = width - BLOCK_SIZE;
        for (int y = from; y < to; y++) {
            int yoffset = y << BLOCK_SIZE_POWER;
            if (yoffset > maxYOffset) {
                yoffset = maxYOffset;
            }
            int top = cap(y, subHeight - 3);
            for (int x = 0; x < subWidth; x++) {
                int xoffset = x << BLOCK_SIZE_POWER;
                if (xoffset > maxXOffset) {
                    xoffset = maxXOffset;
                }
                int left = cap(x, subWidth - 3);
                int sum = 0;
                for (int z = -2; z <= 2; z++) {
                    short[] blackRow = blackPoints[top + z];
                    sum += blackRow[left - 2] + blackRow[left - 1] + blackRow[left] + blackRow[left + 1] + blackRow[left + 2];
                }
                thresholdBlock(luminances, xoffset, yoffset, sum / 25, width, out);
            }
        }
    }

    /** The threshold of each 8 by 8 block is the average black point of the 5 by 5 blocks around it. */
    private static void calculateThresholdForBlock(byte[] luminances, int subWidth, int subHeight, int width, int height,
                                                   short[][] blackPoints, BlackMatrix out) {
        int maxYOffset = height - BLOCK_SIZE;
        int maxXOffset = width - BLOCK_SIZE;
        for (int y = 0; y < subHeight; y++) {
            int yoffset = y << BLOCK_SIZE_POWER;
            if (yoffset > maxYOffset) {
                yoffset = maxYOffset;
            }
            int top = cap(y, subHeight - 3);
            for (int x = 0; x < subWidth; x++) {
                int xoffset = x << BLOCK_SIZE_POWER;
                if (xoffset > maxXOffset) {
                    xoffset = maxXOffset;
                }
                int left = cap(x, subWidth - 3);
                int sum = 0;
                for (int z = -2; z <= 2; z++) {
                    short[] blackRow = blackPoints[top + z];
                    sum += blackRow[left - 2] + blackRow[left - 1] + blackRow[left] + blackRow[left + 1] + blackRow[left + 2];
                }
                thresholdBlock(luminances, xoffset, yoffset, sum / 25, width, out);
            }
        }
    }

    private static int cap(int value, int max) {
        return value < 2 ? 2 : Math.min(value, max);
    }

    /** Blocks at the right and bottom edges overlap their neighbours; a pixel once black stays black. */
    private static void thresholdBlock(byte[] luminances, int xoffset, int yoffset, int threshold, int stride, BlackMatrix out) {
        for (int y = 0, offset = yoffset * stride + xoffset; y < BLOCK_SIZE; y++, offset += stride) {
            long bits = 0;
            for (int x = BLOCK_SIZE - 1; x >= 0; x--) {
                bits = bits << 1 | ((luminances[offset + x] & 0xFF) <= threshold ? 1L : 0L);
            }
            if (bits != 0) {
                out.setBits(xoffset, yoffset + y, bits);
            }
        }
    }

    /**
     * One black point a block: its average, or half its minimum when the block is flat, raised to
     * its neighbours' when they are darker. The loop over rows is ZXing's, quirks included.
     */
    private static short[][] calculateBlackPoints(byte[] luminances, int subWidth, int subHeight, int width, int height) {
        int maxYOffset = height - BLOCK_SIZE;
        int maxXOffset = width - BLOCK_SIZE;
        short[][] blackPoints = new short[subHeight][subWidth];
        for (int y = 0; y < subHeight; y++) {
            int yoffset = y << BLOCK_SIZE_POWER;
            if (yoffset > maxYOffset) {
                yoffset = maxYOffset;
            }
            for (int x = 0; x < subWidth; x++) {
                int xoffset = x << BLOCK_SIZE_POWER;
                if (xoffset > maxXOffset) {
                    xoffset = maxXOffset;
                }
                int sum = 0;
                int min = 0xFF;
                int max = 0;
                for (int yy = 0, offset = yoffset * width + xoffset; yy < BLOCK_SIZE; yy++, offset += width) {
                    for (int xx = 0; xx < BLOCK_SIZE; xx++) {
                        int pixel = luminances[offset + xx] & 0xFF;
                        sum += pixel;
                        if (pixel < min) {
                            min = pixel;
                        }
                        if (pixel > max) {
                            max = pixel;
                        }
                    }
                    // Once the block has contrast, the rest of it only adds to the sum.
                    if (max - min > MIN_DYNAMIC_RANGE) {
                        for (yy++, offset += width; yy < BLOCK_SIZE; yy++, offset += width) {
                            for (int xx = 0; xx < BLOCK_SIZE; xx++) {
                                sum += luminances[offset + xx] & 0xFF;
                            }
                        }
                    }
                }
                int average = sum >> (BLOCK_SIZE_POWER * 2);
                if (max - min <= MIN_DYNAMIC_RANGE) {
                    average = min / 2;
                    if (y > 0 && x > 0) {
                        int averageNeighborBlackPoint =
                                (blackPoints[y - 1][x] + (2 * blackPoints[y][x - 1]) + blackPoints[y - 1][x - 1]) / 4;
                        if (min < averageNeighborBlackPoint) {
                            average = averageNeighborBlackPoint;
                        }
                    }
                }
                blackPoints[y][x] = (short) average;
            }
        }
        return blackPoints;
    }

    private void initArrays(int luminanceSize) {
        if (luminances.length < luminanceSize) {
            luminances = new byte[luminanceSize];
        }
        java.util.Arrays.fill(buckets, 0);
    }

    /**
     * The valley between the two peaks of a 32-bucket histogram, closer to the white one, or -1 when
     * the peaks are too close to tell black from white.
     */
    private static int estimateBlackPoint(int[] buckets) {
        int numBuckets = buckets.length;
        int maxBucketCount = 0;
        int firstPeak = 0;
        int firstPeakSize = 0;
        for (int x = 0; x < numBuckets; x++) {
            if (buckets[x] > firstPeakSize) {
                firstPeak = x;
                firstPeakSize = buckets[x];
            }
            if (buckets[x] > maxBucketCount) {
                maxBucketCount = buckets[x];
            }
        }
        // The second peak is scored by its height times the square of its distance from the first.
        int secondPeak = 0;
        int secondPeakScore = 0;
        for (int x = 0; x < numBuckets; x++) {
            int distanceToBiggest = x - firstPeak;
            int score = buckets[x] * distanceToBiggest * distanceToBiggest;
            if (score > secondPeakScore) {
                secondPeak = x;
                secondPeakScore = score;
            }
        }
        if (firstPeak > secondPeak) {
            int temp = firstPeak;
            firstPeak = secondPeak;
            secondPeak = temp;
        }
        if (secondPeak - firstPeak <= numBuckets / 16) {
            return -1;
        }
        int bestValley = secondPeak - 1;
        int bestValleyScore = -1;
        for (int x = secondPeak - 1; x > firstPeak; x--) {
            int fromFirst = x - firstPeak;
            int score = fromFirst * fromFirst * (secondPeak - x) * (maxBucketCount - buckets[x]);
            if (score > bestValleyScore) {
                bestValley = x;
                bestValleyScore = score;
            }
        }
        return bestValley << LUMINANCE_SHIFT;
    }
}
