/*
 * Copyright 2009 ZXing authors
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.image;

import java.awt.image.BufferedImage;
import java.util.function.IntBinaryOperator;

/** Grayscale conversions between {@link BufferedImage} and {@link GrayU8}. */
public final class GrayImages {
    private GrayImages() {
    }

    /**
     * The same pre-gamma samples as the original luminance plane. Read only the
     * pixels needed to check a candidate, even on a large image or a sub-image.
     */
    public static IntBinaryOperator byteSamples(BufferedImage image) {
        return RgbRows.byteSamples(image);
    }

    /**
     * The gray the scan ladder works on: {@code (77 R + 150 G + 29 B + 128) >> 8} of what
     * {@link BufferedImage#getRGB} returns. Alpha is ignored.
     */
    public static GrayU8 from(BufferedImage image) {
        return convert(image, false).gray();
    }

    /** Check every colour channel before discarding a frame with constant luminance. */
    public static boolean singleColour(BufferedImage image) {
        RgbRows rows = new RgbRows(image);
        int[] row = new int[image.getWidth()];
        int first = image.getRGB(0, 0);
        for (int y = 0; y < image.getHeight(); y++) {
            rows.read(y, row);
            for (int pixel : row) {
                if (pixel != first) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Both grays of {@link #convert(BufferedImage, boolean)}, from one pass over the image.
     *
     * @param gray  {@link #from(BufferedImage)}
     * @param zxing the bytes ZXing's {@code BufferedImageLuminanceSource} holds for the same image,
     *              or {@code null} when not asked for
     */
    public record Converted(GrayU8 gray, GrayU8 zxing) {
    }

    /**
     * {@link #from(BufferedImage)}, and with {@code withZxing} also the luminance ZXing's
     * {@code BufferedImageLuminanceSource} would build: {@code (306 R + 601 G + 117 B + 512) >> 10},
     * a fully transparent pixel as white, and the raw samples of an 8-bit gray image.
     */
    public static Converted convert(BufferedImage image, boolean withZxing) {
        return convert(image, withZxing, tasks -> tasks.forEach(Runnable::run));
    }

    /**
     * {@link #convert(BufferedImage, boolean)} in bands of rows that {@code runAll} may convert side
     * by side, each pixel as before. The common rasters are read straight from the array behind them
     * ({@link DirectGray}), which marks their data buffer untrackable. An image in a layout of its own
     * is converted through its colour model, which is not known to be safe for several threads, in one
     * band.
     */
    public static Converted convert(BufferedImage image, boolean withZxing, java.util.function.Consumer<java.util.List<Runnable>> runAll) {
        int width = image.getWidth();
        int height = image.getHeight();
        GrayU8 gray = new GrayU8(width, height);
        GrayU8 zxing = withZxing ? new GrayU8(width, height) : null;
        DirectGray direct = DirectGray.of(image);
        int bands = direct == null && new RgbRows(image).isGeneric() ? 1 : Math.max(1, Math.min(CONVERT_BANDS, height / CONVERT_ROWS));
        java.util.List<Runnable> tasks = new java.util.ArrayList<>(bands);
        for (int band = 0; band < bands; band++) {
            int from = (int) ((long) height * band / bands);
            int to = (int) ((long) height * (band + 1) / bands);
            if (direct != null) {
                tasks.add(() -> direct.convertRows(width, from, to, gray.data, withZxing ? zxing.data : null));
            } else {
                tasks.add(() -> convertRows(image, withZxing, gray, zxing, from, to));
            }
        }
        runAll.accept(tasks);
        return new Converted(gray, zxing);
    }

    /** Only the original luminance plane of {@link #convert}, including raw byte-gray samples. */
    public static GrayU8 original(BufferedImage image) {
        RgbRows rows = new RgbRows(image);
        int width = image.getWidth();
        GrayU8 result = new GrayU8(width, image.getHeight());
        if (rows.isByteGray()) {
            image.getRaster().getDataElements(0, 0, width, image.getHeight(), result.data);
        } else {
            int[] row = new int[width];
            for (int y = 0; y < image.getHeight(); y++) {
                rows.read(y, row);
                for (int x = 0; x < width; x++) {
                    result.data[y * width + x] = (byte) zxingLuma(row[x]);
                }
            }
        }
        return result;
    }

    /** Bands {@link #convert} cuts an image into at most, and the rows a band holds at least. */
    private static final int CONVERT_BANDS = 8;
    private static final int CONVERT_ROWS = 64;

    /** Rows {@code from} to {@code to} of {@code image} into {@code gray} and, when asked, {@code zxing}. */
    private static void convertRows(BufferedImage image, boolean withZxing, GrayU8 gray, GrayU8 zxing, int from, int to) {
        int width = image.getWidth();
        RgbRows rows = new RgbRows(image);
        boolean rawGray = withZxing && rows.isByteGray();
        int[] argb = new int[width];
        byte[] raw = rawGray ? new byte[width] : null;
        byte[] out = gray.data;
        byte[] zout = withZxing ? zxing.data : null;
        for (int y = from, row = from * width; y < to; y++, row += width) {
            rows.read(y, argb);
            for (int x = 0; x < width; x++) {
                out[row + x] = (byte) luma(argb[x]);
            }
            if (rawGray) {
                rows.readGray(y, raw);
                System.arraycopy(raw, 0, zout, row, width);
            } else if (withZxing) {
                for (int x = 0; x < width; x++) {
                    zout[row + x] = (byte) zxingLuma(argb[x]);
                }
            }
        }
    }

    /**
     * The brightest and the darkest channel of each pixel, {@code max(R, G, B)} and
     * {@code min(R, G, B)}, or null when fewer than {@link #COLOURFUL_SHARE} of the pixels are
     * coloured. On the brightest channel a coloured background turns light under dark bars, black on
     * red for one; on the darkest, coloured bars turn dark on a light background. Luma keeps neither
     * contrast: red reads as a dark gray.
     */
    public static GrayU8[] channels(BufferedImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        DirectGray direct = DirectGray.of(image);
        RgbRows rows = direct == null ? new RgbRows(image) : null;
        if (direct != null ? direct.isGray() : rows.isByteGray()) {
            return null;
        }
        GrayU8 bright = new GrayU8(width, height);
        GrayU8 dark = new GrayU8(width, height);
        long coloured = direct != null
                ? direct.channels(width, height, bright.data, dark.data, COLOURED)
                : channels(rows, width, height, bright.data, dark.data);
        if (coloured < COLOURFUL_SHARE * width * (double) height) {
            return null;
        }
        return new GrayU8[]{bright, dark};
    }

    /** The planes of {@link #channels} from {@code rows}; returns how many pixels are coloured. */
    private static long channels(RgbRows rows, int width, int height, byte[] bright, byte[] dark) {
        int[] argb = new int[width];
        long coloured = 0;
        for (int y = 0, row = 0; y < height; y++, row += width) {
            rows.read(y, argb);
            for (int x = 0; x < width; x++) {
                int p = argb[x];
                int r = p >> 16 & 255;
                int g = p >> 8 & 255;
                int b = p & 255;
                int high = Math.max(r, Math.max(g, b));
                int low = Math.min(r, Math.min(g, b));
                bright[row + x] = (byte) high;
                dark[row + x] = (byte) low;
                if (high - low > COLOURED) {
                    coloured++;
                }
            }
        }
        return coloured;
    }

    /** A pixel whose channels spread more than this is coloured. */
    private static final int COLOURED = 40;
    /** The share of coloured pixels below which an image is read as gray only. */
    private static final double COLOURFUL_SHARE = 0.02;

    /** Stretches the 1st–99th percentile range to 0..255. Returns {@code gray} when contrast is already tiny. */
    public static GrayU8 stretch(GrayU8 gray) {
        int[] hist = histogram(gray);
        int total = gray.width * gray.height;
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
        // Each of the 256 values maps to the byte it always did, so the frame is mapped through a table.
        double scale = 255.0 / (hi - lo);
        byte[] map = new byte[256];
        for (int value = 0; value < 256; value++) {
            map[value] = (byte) clamp((int) Math.round((value - lo) * scale));
        }
        GrayU8 out = new GrayU8(gray.width, gray.height);
        byte[] src = gray.data;
        byte[] dst = out.data;
        for (int y = 0; y < gray.height; y++) {
            int from = gray.startIndex + y * gray.stride;
            int to = out.startIndex + y * out.stride;
            for (int x = 0; x < gray.width; x++) {
                dst[to + x] = map[src[from + x] & 255];
            }
        }
        return out;
    }

    /**
     * The histogram of {@code gray}, counted into four tables, one for each pixel of a group of four,
     * so a run of equal pixels does not wait on the count it just raised.
     */
    static int[] histogram(GrayU8 gray) {
        int[] h0 = new int[256];
        int[] h1 = new int[256];
        int[] h2 = new int[256];
        int[] h3 = new int[256];
        byte[] data = gray.data;
        int width = gray.width;
        for (int y = 0; y < gray.height; y++) {
            int row = gray.startIndex + y * gray.stride;
            int x = 0;
            for (; x + 3 < width; x += 4) {
                h0[data[row + x] & 255]++;
                h1[data[row + x + 1] & 255]++;
                h2[data[row + x + 2] & 255]++;
                h3[data[row + x + 3] & 255]++;
            }
            for (; x < width; x++) {
                h0[data[row + x] & 255]++;
            }
        }
        for (int value = 0; value < 256; value++) {
            h0[value] += h1[value] + h2[value] + h3[value];
        }
        return h0;
    }

    /**
     * Removes a slow illumination field by subtracting a wide box blur and expanding the residual
     * around mid-gray. Helps glare and uneven lighting before a global binarizer sees the image.
     */
    public static GrayU8 flattenIllumination(GrayU8 gray) {
        int radius = Math.max(8, Math.min(gray.width, gray.height) / 16);
        GrayU8 out = new GrayU8(gray.width, gray.height);
        byte[] src = gray.data;
        byte[] dst = out.data;
        // The blur comes a row at a time, without a frame of its own.
        BoxMean.rows(gray, radius, (y, mean) -> {
            int from = gray.startIndex + y * gray.stride;
            int at = y * gray.width;
            for (int x = 0; x < gray.width; x++) {
                int residual = (src[from + x] & 255) - (mean[x] & 255);
                dst[at + x] = (byte) clamp(128 + residual * 3);
            }
        });
        return out;
    }

    /**
     * 3×3 median. The QR trace uses this only after local average missed, so salt-and-pepper
     * can be retried without changing finder thresholds. Edge pixels repeat the border.
     *
     * <p>Each column of three is sorted once and shared by the three windows that contain it.
     * The median of a window is then the median of the largest column minimum, the median of the
     * column medians and the smallest column maximum, which is exactly the median of its nine
     * values.
     */
    public static GrayU8 median3(GrayU8 gray) {
        int width = gray.width;
        int height = gray.height;
        GrayU8 out = new GrayU8(width, height);
        byte[] src = gray.data;
        byte[] dst = out.data;
        int[] low = new int[width];
        int[] middle = new int[width];
        int[] high = new int[width];
        for (int y = 0; y < height; y++) {
            int top = gray.startIndex + Math.max(0, y - 1) * gray.stride;
            int mid = gray.startIndex + y * gray.stride;
            int bot = gray.startIndex + Math.min(height - 1, y + 1) * gray.stride;
            for (int x = 0; x < width; x++) {
                int a = src[top + x] & 255;
                int b = src[mid + x] & 255;
                int c = src[bot + x] & 255;
                int lo = Math.min(a, Math.min(b, c));
                int hi = Math.max(a, Math.max(b, c));
                low[x] = lo;
                high[x] = hi;
                middle[x] = a + b + c - lo - hi;
            }
            int dest = out.startIndex + y * out.stride;
            for (int x = 0; x < width; x++) {
                int left = x == 0 ? 0 : x - 1;
                int right = x == width - 1 ? x : x + 1;
                int maxLow = Math.max(low[left], Math.max(low[x], low[right]));
                int midMiddle = median3(middle[left], middle[x], middle[right]);
                int minHigh = Math.min(high[left], Math.min(high[x], high[right]));
                dst[dest + x] = (byte) median3(maxLow, midMiddle, minHigh);
            }
        }
        return out;
    }

    private static int median3(int a, int b, int c) {
        return Math.max(Math.min(a, b), Math.min(Math.max(a, b), c));
    }

    public static GrayU8 invert(GrayU8 gray) {
        GrayU8 out = new GrayU8(gray.width, gray.height);
        for (int y = 0; y < gray.height; y++) {
            for (int x = 0; x < gray.width; x++) {
                out.set(x, y, 255 - gray.get(x, y));
            }
        }
        return out;
    }

    /**
     * Horizontal unsharp mask. A box blur of {@code radius} is subtracted, scaled by {@code amount}.
     * Vertical edges stay put, so a deskewed barcode keeps its bar heights while thin bars separate.
     * Flat rows are unchanged. Values clamp to 0..255.
     */
    public static GrayU8 unsharpHorizontal(GrayU8 gray, int radius, double amount) {
        if (radius < 1) {
            throw new IllegalArgumentException("radius must be at least 1");
        }
        GrayU8 out = new GrayU8(gray.width, gray.height);
        int width = gray.width;
        int[] row = new int[width];
        long[] prefix = new long[width + 1];
        for (int y = 0; y < gray.height; y++) {
            for (int x = 0; x < width; x++) {
                row[x] = gray.get(x, y);
                prefix[x + 1] = prefix[x] + row[x];
            }
            for (int x = 0; x < width; x++) {
                int left = Math.max(0, x - radius);
                int right = Math.min(width - 1, x + radius);
                int blur = (int) ((prefix[right + 1] - prefix[left]) / (right - left + 1));
                int value = (int) Math.round(row[x] + amount * (row[x] - blur));
                out.set(x, y, clamp(value));
            }
        }
        return out;
    }

    /** Binary images use 0 and 1, with 1 as the dark foreground. ZXing wants 0 dark and 255 light. */
    /** The gray of black bits, as {@link #binaryToLuma} gives it for a thresholded frame: 0 for black, 255 for white. */
    public static GrayU8 luma(BlackMatrix bits) {
        GrayU8 out = new GrayU8(bits.width(), bits.height());
        for (int y = 0; y < bits.height(); y++) {
            int row = out.startIndex + y * out.stride;
            for (int x = 0; x < bits.width(); x++) {
                out.data[row + x] = bits.get(x, y) ? 0 : (byte) 255;
            }
        }
        return out;
    }

    public static GrayU8 binaryToLuma(GrayU8 binary) {
        GrayU8 out = new GrayU8(binary.width, binary.height);
        for (int y = 0; y < binary.height; y++) {
            for (int x = 0; x < binary.width; x++) {
                out.set(x, y, binary.get(x, y) == 0 ? 255 : 0);
            }
        }
        return out;
    }

    static int clamp(int value) {
        if (value < 0) {
            return 0;
        }
        return Math.min(value, 255);
    }

    private static int zxingLuma(int argb) {
        if ((argb & 0xFF000000) == 0) {
            return 0xFF;
        }
        return (306 * ((argb >> 16) & 0xFF) + 601 * ((argb >> 8) & 0xFF) + 117 * (argb & 0xFF) + 0x200) >> 10;
    }

    private static int luma(int rgb) {
        int r = (rgb >>> 16) & 0xFF;
        int g = (rgb >>> 8) & 0xFF;
        int b = rgb & 0xFF;
        return (r * 77 + g * 150 + b * 29 + 128) >> 8;
    }
}
