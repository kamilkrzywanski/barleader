/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.image;

import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.ComponentSampleModel;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.awt.image.Raster;
import java.awt.image.SinglePixelPackedSampleModel;

/**
 * The grays of {@link GrayImages#convert} and the planes of {@link GrayImages#channels(BufferedImage)}, read straight
 * from the array behind the raster of an image in one of the layouts {@link RgbRows} reads row by row,
 * in one pass. {@link RgbRows} copies each row out of the raster first, which for
 * {@code TYPE_3BYTE_BGR} reorders the bytes pixel by pixel, packs them into ARGB ints, and each gray
 * then takes a pass of its own. The bytes written are the same.
 *
 * <p>Taking the array of a {@link java.awt.image.DataBuffer} marks it untrackable: Java 2D no longer
 * caches that image, in video memory say.
 */
final class DirectGray {
    private final byte[] bytes;
    private final int[] ints;
    /** Index of the first sample of pixel (0, 0), and the steps to the next row and the next pixel. */
    private final int offset;
    private final int scanline;
    private final int pixelStride;
    /** Offsets of red, green, blue and alpha in a pixel of bytes; alpha -1 when there is none. */
    private final int red;
    private final int green;
    private final int blue;
    private final int alpha;
    /** Whether the ints carry alpha ({@code TYPE_INT_ARGB}); without, every pixel is opaque. */
    private final boolean intAlpha;
    /** For an 8-bit gray image, the ladder's gray of each raw sample; else null. */
    private final byte[] grayLuma;

    private DirectGray(byte[] bytes, int[] ints, int offset, int scanline, int pixelStride, int red, int green, int blue,
                       int alpha, boolean intAlpha, byte[] grayLuma) {
        this.bytes = bytes;
        this.ints = ints;
        this.offset = offset;
        this.scanline = scanline;
        this.pixelStride = pixelStride;
        this.red = red;
        this.green = green;
        this.blue = blue;
        this.alpha = alpha;
        this.intAlpha = intAlpha;
        this.grayLuma = grayLuma;
    }

    /**
     * The direct reader of {@code image}, or null when its layout or its raster is one to read through
     * {@link RgbRows}. A data buffer that starts past the first element of its array is read through
     * {@link RgbRows} as well: {@code ByteInterleavedRaster.getDataElements}, which {@code getRGB} and
     * {@link RgbRows} read through, leaves that offset out where {@code getSample} counts it (JDK 21),
     * and such an image keeps the pixels it had. ImageIO does not make one.
     */
    static DirectGray of(BufferedImage image) {
        if (new RgbRows(image).isGeneric() || image.getRaster().getDataBuffer().getOffset() != 0) {
            return null;
        }
        Raster raster = image.getRaster();
        // The sample model counts from the corner of the parent raster; a sub-image starts this far into it.
        int dx = -raster.getSampleModelTranslateX();
        int dy = -raster.getSampleModelTranslateY();
        switch (image.getType()) {
            case BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_4BYTE_ABGR, BufferedImage.TYPE_BYTE_GRAY -> {
                if (!(raster.getSampleModel() instanceof ComponentSampleModel model)
                        || !(raster.getDataBuffer() instanceof DataBufferByte buffer) || buffer.getNumBanks() != 1) {
                    return null;
                }
                for (int bank : model.getBankIndices()) {
                    if (bank != 0) {
                        return null;
                    }
                }
                int[] bands = model.getBandOffsets();
                int stride = model.getPixelStride();
                int start = dy * model.getScanlineStride() + dx * stride;
                if (image.getType() == BufferedImage.TYPE_BYTE_GRAY) {
                    return new DirectGray(buffer.getData(), null, start + bands[0], model.getScanlineStride(), stride,
                            0, 0, 0, -1, false, grayTable(image.getColorModel()));
                }
                int alphaBand = bands.length > 3 ? bands[3] : -1;
                return new DirectGray(buffer.getData(), null, start, model.getScanlineStride(), stride,
                        bands[0], bands[1], bands[2], alphaBand, false, null);
            }
            case BufferedImage.TYPE_INT_RGB, BufferedImage.TYPE_INT_ARGB -> {
                if (!(raster.getSampleModel() instanceof SinglePixelPackedSampleModel model)
                        || !(raster.getDataBuffer() instanceof DataBufferInt buffer) || buffer.getNumBanks() != 1) {
                    return null;
                }
                int start = dy * model.getScanlineStride() + dx;
                return new DirectGray(null, buffer.getData(), start, model.getScanlineStride(), 1, 0, 0, 0, -1,
                        image.getType() == BufferedImage.TYPE_INT_ARGB, null);
            }
            default -> {
                return null;
            }
        }
    }

    /** The ladder's gray of what {@link RgbRows} gives for each raw sample, through the colour model. */
    private static byte[] grayTable(ColorModel model) {
        byte[] table = new byte[256];
        byte[] sample = new byte[1];
        for (int value = 0; value < 256; value++) {
            sample[0] = (byte) value;
            int rgb = model.getRGB(sample);
            table[value] = (byte) luma(rgb >>> 16 & 255, rgb >>> 8 & 255, rgb & 255);
        }
        return table;
    }

    /** {@code true} for an 8-bit gray image, which has no colour planes. */
    boolean isGray() {
        return grayLuma != null;
    }

    /** The same ladder samples as convertRows, without retaining a full plane.
     * Skip identical rows within a block via the JDK's bulk array comparison. */
    boolean sampleRow(int width, int y, int step, boolean compare, byte[] row) {
        int base = offset + y * scanline;
        if (ints != null) {
            if (compare && java.util.Arrays.equals(ints, base, base + width,
                    ints, base - step * scanline, base - step * scanline + width)) {
                return false;
            }
            for (int x = 0; x < width; x += step) {
                int p = ints[base + x];
                row[x] = (byte) luma(p >>> 16 & 255, p >>> 8 & 255, p & 255);
            }
        } else {
            // End at the first component of the last pixel. For a multichannel
            // raster compare through its last colour component as well.
            int end = base + (width - 1) * pixelStride + Math.max(red, Math.max(green, blue)) + 1;
            if (compare && java.util.Arrays.equals(bytes, base, end,
                    bytes, base - step * scanline, end - step * scanline)) {
                return false;
            }
            if (grayLuma != null) {
                for (int x = 0; x < width; x += step) {
                    row[x] = grayLuma[bytes[base + x * pixelStride] & 255];
                }
            } else {
                for (int x = 0; x < width; x += step) {
                    int i = base + x * pixelStride;
                    row[x] = (byte) luma(bytes[i + red] & 255, bytes[i + green] & 255, bytes[i + blue] & 255);
                }
            }
        }
        return true;
    }

    /** Rows {@code from} to {@code to} into {@code out} and, unless null, {@code zout}: the bytes of {@link GrayImages#convert}. */
    void convertRows(int width, int from, int to, byte[] out, byte[] zout) {
        if (grayLuma != null) {
            grayRows(width, from, to, out, zout);
        } else if (ints != null) {
            intRows(width, from, to, out, zout);
        } else if (pixelStride == 3 && alpha < 0 && zout != null) {
            rows3(width, from, to, out, zout);
        } else if (pixelStride == 4 && alpha >= 0 && zout != null) {
            rows4(width, from, to, out, zout);
        } else {
            anyRows(width, from, to, out, zout);
        }
    }

    /*
     * Both grays from one sum per pixel: the weights of the ladder's gray in the low 20 bits of a long,
     * ZXing's above them. The low sum stays below 2^16, so (v & 0xFFFFF) >> 8 is the ladder's gray,
     * (77 R + 150 G + 29 B + 128) >> 8, and v >>> 30 is ZXing's, (306 R + 601 G + 117 B + 512) >> 10:
     * the same bytes from three multiplies instead of six. The pixel is indexed from x times a constant,
     * so the JIT can take the bounds checks out of the loop.
     */
    private static final long WEIGHT_R = 77L | 306L << 20;
    private static final long WEIGHT_G = 150L | 601L << 20;
    private static final long WEIGHT_B = 29L | 117L << 20;
    private static final long ROUNDING = 128L | 0x200L << 20;

    /** Three bytes a pixel without alpha ({@code TYPE_3BYTE_BGR}), both grays. */
    private void rows3(int width, int from, int to, byte[] out, byte[] zout) {
        byte[] d = bytes;
        int ro = red;
        int go = green;
        int bo = blue;
        for (int y = from; y < to; y++) {
            int src = offset + y * scanline;
            int dst = y * width;
            for (int x = 0; x < width; x++) {
                int i = src + 3 * x;
                long v = (d[i + ro] & 255) * WEIGHT_R + (d[i + go] & 255) * WEIGHT_G + (d[i + bo] & 255) * WEIGHT_B + ROUNDING;
                out[dst + x] = (byte) ((v & 0xFFFFF) >> 8);
                zout[dst + x] = (byte) (v >>> 30);
            }
        }
    }

    /** Four bytes a pixel with alpha ({@code TYPE_4BYTE_ABGR}), both grays; a fully transparent pixel is white to ZXing. */
    private void rows4(int width, int from, int to, byte[] out, byte[] zout) {
        byte[] d = bytes;
        int ro = red;
        int go = green;
        int bo = blue;
        int ao = alpha;
        for (int y = from; y < to; y++) {
            int src = offset + y * scanline;
            int dst = y * width;
            for (int x = 0; x < width; x++) {
                int i = src + 4 * x;
                long v = (d[i + ro] & 255) * WEIGHT_R + (d[i + go] & 255) * WEIGHT_G + (d[i + bo] & 255) * WEIGHT_B + ROUNDING;
                out[dst + x] = (byte) ((v & 0xFFFFF) >> 8);
                zout[dst + x] = d[i + ao] == 0 ? (byte) 0xFF : (byte) (v >>> 30);
            }
        }
    }

    /** Bytes of any pixel stride, the ladder's gray alone or both. */
    private void anyRows(int width, int from, int to, byte[] out, byte[] zout) {
        for (int y = from; y < to; y++) {
            int src = offset + y * scanline;
            int dst = y * width;
            for (int x = 0; x < width; x++, src += pixelStride) {
                int r = bytes[src + red] & 255;
                int g = bytes[src + green] & 255;
                int b = bytes[src + blue] & 255;
                out[dst + x] = (byte) luma(r, g, b);
                if (zout != null) {
                    zout[dst + x] = alpha >= 0 && bytes[src + alpha] == 0 ? (byte) 0xFF : (byte) zxingLuma(r, g, b);
                }
            }
        }
    }

    /** An 8-bit gray image: the ladder's gray through the colour model, ZXing's the raw samples. */
    private void grayRows(int width, int from, int to, byte[] out, byte[] zout) {
        for (int y = from; y < to; y++) {
            int src = offset + y * scanline;
            int dst = y * width;
            if (zout != null && pixelStride == 1) {
                System.arraycopy(bytes, src, zout, dst, width);
            }
            for (int x = 0; x < width; x++, src += pixelStride) {
                byte raw = bytes[src];
                out[dst + x] = grayLuma[raw & 255];
                if (zout != null && pixelStride != 1) {
                    zout[dst + x] = raw;
                }
            }
        }
    }

    private void intRows(int width, int from, int to, byte[] out, byte[] zout) {
        for (int y = from; y < to; y++) {
            int src = offset + y * scanline;
            int dst = y * width;
            for (int x = 0; x < width; x++) {
                int p = ints[src + x];
                int r = p >>> 16 & 255;
                int g = p >>> 8 & 255;
                int b = p & 255;
                out[dst + x] = (byte) luma(r, g, b);
                if (zout != null) {
                    zout[dst + x] = intAlpha && (p & 0xFF000000) == 0 ? (byte) 0xFF : (byte) zxingLuma(r, g, b);
                }
            }
        }
    }

    /**
     * The planes of {@link GrayImages#channels(BufferedImage)} into {@code bright} and {@code dark}; returns how many
     * pixels spread their channels more than {@code coloured}. Not for a gray image.
     */
    long channels(int width, int height, byte[] bright, byte[] dark, int coloured) {
        long count = 0;
        int ro = red;
        int go = green;
        int bo = blue;
        for (int y = 0; y < height; y++) {
            int src = offset + y * scanline;
            int dst = y * width;
            if (ints != null) {
                for (int x = 0; x < width; x++) {
                    int p = ints[src + x];
                    count += plane(p >>> 16 & 255, p >>> 8 & 255, p & 255, bright, dark, dst + x, coloured);
                }
            } else if (pixelStride == 3) {
                for (int x = 0; x < width; x++) {
                    int i = src + 3 * x;
                    count += plane(bytes[i + ro] & 255, bytes[i + go] & 255, bytes[i + bo] & 255, bright, dark, dst + x, coloured);
                }
            } else if (pixelStride == 4) {
                for (int x = 0; x < width; x++) {
                    int i = src + 4 * x;
                    count += plane(bytes[i + ro] & 255, bytes[i + go] & 255, bytes[i + bo] & 255, bright, dark, dst + x, coloured);
                }
            } else {
                for (int x = 0; x < width; x++) {
                    int i = src + pixelStride * x;
                    count += plane(bytes[i + ro] & 255, bytes[i + go] & 255, bytes[i + bo] & 255, bright, dark, dst + x, coloured);
                }
            }
        }
        return count;
    }

    /** One pixel of the planes; 1 when it is coloured. */
    private static int plane(int r, int g, int b, byte[] bright, byte[] dark, int at, int coloured) {
        int high = Math.max(r, Math.max(g, b));
        int low = Math.min(r, Math.min(g, b));
        bright[at] = (byte) high;
        dark[at] = (byte) low;
        return high - low > coloured ? 1 : 0;
    }

    private static int luma(int r, int g, int b) {
        return (r * 77 + g * 150 + b * 29 + 128) >> 8;
    }

    private static int zxingLuma(int r, int g, int b) {
        return (306 * r + 601 * g + 117 * b + 0x200) >> 10;
    }
}
