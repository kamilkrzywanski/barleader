package io.github.kamilkrzywanski.barleader.image;

import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.awt.image.DirectColorModel;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link GrayImages#convert} and {@link GrayImages#channels(BufferedImage)} read common rasters straight from the
 * array behind them instead of through {@code getRGB}. Both grays must stay byte for byte what the
 * per-pixel paths produced: the ladder gray from {@code getRGB}, and the ZXing luminance from
 * {@code BufferedImageLuminanceSource}; and the planes the brightest and darkest channel of
 * {@code getRGB}.
 */
class GrayConversionTest {
    private static final int[] TYPES = {
            BufferedImage.TYPE_INT_RGB,
            BufferedImage.TYPE_INT_ARGB,
            BufferedImage.TYPE_INT_ARGB_PRE,
            BufferedImage.TYPE_INT_BGR,
            BufferedImage.TYPE_3BYTE_BGR,
            BufferedImage.TYPE_4BYTE_ABGR,
            BufferedImage.TYPE_4BYTE_ABGR_PRE,
            BufferedImage.TYPE_BYTE_GRAY,
            BufferedImage.TYPE_USHORT_GRAY,
            BufferedImage.TYPE_USHORT_565_RGB,
            BufferedImage.TYPE_USHORT_555_RGB,
            BufferedImage.TYPE_BYTE_INDEXED,
            BufferedImage.TYPE_BYTE_BINARY
    };

    @Test
    void matchesGetRgbAndZxingOnEveryImageType() {
        Random random = new Random(7);
        for (int type : TYPES) {
            BufferedImage image = noisy(type, 37, 23, random);
            assertSame(image, "type " + type);
            assertSame(image.getSubimage(5, 3, 21, 17), "sub-image of type " + type);
        }
    }

    @Test
    void channelsMatchGetRgbOnEveryImageType() {
        Random random = new Random(11);
        for (int type : TYPES) {
            BufferedImage image = noisy(type, 37, 23, random);
            assertSameChannels(image, "type " + type);
            assertSameChannels(image.getSubimage(5, 3, 21, 17), "sub-image of type " + type);
        }
    }

    /**
     * Rows longer than the image are read from the array; a data buffer that starts past the first
     * element of its array is read as {@code getRGB} reads it, which for bytes leaves that offset out.
     */
    @Test
    void rastersWithPaddedRowsOrAnOffsetConvertAsGetRgbReadsThem() {
        Random random = new Random(13);
        int[] types = {BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_4BYTE_ABGR, BufferedImage.TYPE_BYTE_GRAY,
                BufferedImage.TYPE_INT_RGB, BufferedImage.TYPE_INT_ARGB};
        for (int type : types) {
            for (int offset : new int[]{0, 5}) {
                BufferedImage image = padded(type, 19, 11, offset, random);
                String label = "padded raster of type " + type + " with offset " + offset;
                assertEquals(type, image.getType(), label + " keeps its type");
                BufferedImage sub = image.getSubimage(2, 1, 15, 9);
                if (offset == 0) {
                    assertNotNull(DirectGray.of(image), label + " is read from its array");
                    assertNotNull(DirectGray.of(sub), "sub-image of " + label + " is read from its array");
                } else {
                    assertNull(DirectGray.of(image), label + " is read through its raster");
                }
                assertSame(image, label);
                assertSameChannels(image, label);
                assertSame(sub, "sub-image of " + label);
                assertSameChannels(sub, "sub-image of " + label);
            }
        }
    }

    @Test
    void rawSamplesMatchTheOriginalPlaneEvenOnPaddedSubImages() {
        for (int offset : new int[]{0, 5}) {
            var parent = padded(BufferedImage.TYPE_BYTE_GRAY, 37, 23, offset, new Random(813));
            for (var image : new BufferedImage[]{parent, parent.getSubimage(7, 3, 21, 17)}) {
                var samples = GrayImages.byteSamples(image);
                var expected = GrayImages.original(image);
                assertNotNull(samples);
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 0; x < image.getWidth(); x++) {
                        assertEquals(expected.get(x, y), samples.applyAsInt(x, y));
                    }
                }
            }
        }
        assertNull(GrayImages.byteSamples(new BufferedImage(37, 23, BufferedImage.TYPE_INT_ARGB)));
    }

    /** An image of {@code type} on rows padded past its width, its data buffer {@code offset} into the array, all of it noise. */
    private static BufferedImage padded(int type, int width, int height, int offset, Random random) {
        ColorSpace srgb = ColorSpace.getInstance(ColorSpace.CS_sRGB);
        if (type == BufferedImage.TYPE_INT_RGB || type == BufferedImage.TYPE_INT_ARGB) {
            boolean alpha = type == BufferedImage.TYPE_INT_ARGB;
            int line = width + 5;
            int[] ints = new int[offset + line * height];
            for (int i = 0; i < ints.length; i++) {
                ints[i] = random.nextInt();
            }
            int[] masks = alpha ? new int[]{0xFF0000, 0xFF00, 0xFF, 0xFF000000} : new int[]{0xFF0000, 0xFF00, 0xFF};
            WritableRaster raster = Raster.createPackedRaster(new DataBufferInt(ints, line * height, offset), width, height, line, masks, null);
            DirectColorModel model = alpha
                    ? new DirectColorModel(32, 0xFF0000, 0xFF00, 0xFF, 0xFF000000)
                    : new DirectColorModel(24, 0xFF0000, 0xFF00, 0xFF);
            return new BufferedImage(model, raster, false, null);
        }
        int bands = type == BufferedImage.TYPE_3BYTE_BGR ? 3 : type == BufferedImage.TYPE_4BYTE_ABGR ? 4 : 1;
        int line = width * bands + 7;
        byte[] bytes = new byte[offset + line * height];
        random.nextBytes(bytes);
        int[] bandOffsets = bands == 3 ? new int[]{2, 1, 0} : bands == 4 ? new int[]{3, 2, 1, 0} : new int[]{0};
        WritableRaster raster = Raster.createInterleavedRaster(
                new DataBufferByte(bytes, line * height, offset), width, height, line, bands, bandOffsets, null);
        ComponentColorModel model = bands == 1
                ? new ComponentColorModel(ColorSpace.getInstance(ColorSpace.CS_GRAY), false, false, Transparency.OPAQUE, DataBuffer.TYPE_BYTE)
                : new ComponentColorModel(srgb, bands == 4, false, bands == 4 ? Transparency.TRANSLUCENT : Transparency.OPAQUE, DataBuffer.TYPE_BYTE);
        return new BufferedImage(model, raster, false, null);
    }

    @Test
    void transparentPixelsAreWhiteOnlyForZxing() {
        for (int type : new int[]{BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_4BYTE_ABGR}) {
            BufferedImage image = new BufferedImage(8, 4, type);
            image.setRGB(1, 1, 0x00000000);
            image.setRGB(2, 1, 0x80102030);
            image.setRGB(3, 2, 0x00FFFFFF);
            image.setRGB(4, 2, 0x01000000);
            assertSame(image, "transparent pixels of type " + type);
        }
    }

    @Test
    void nonSrgbColourSpaceFallsBackToGetRgb() {
        ComponentColorModel model = new ComponentColorModel(
                ColorSpace.getInstance(ColorSpace.CS_LINEAR_RGB), false, false, Transparency.OPAQUE, DataBuffer.TYPE_BYTE);
        WritableRaster raster = Raster.createInterleavedRaster(DataBuffer.TYPE_BYTE, 19, 11, 3, null);
        Random random = new Random(3);
        for (int y = 0; y < 11; y++) {
            for (int x = 0; x < 19; x++) {
                raster.setPixel(x, y, new int[]{random.nextInt(256), random.nextInt(256), random.nextInt(256)});
            }
        }
        assertSame(new BufferedImage(model, raster, false, null), "linear RGB");
    }

    /** Bands of rows converted side by side give the same grays as the image in one band, the odd colour model included. */
    @Test
    void bandsSideBySideConvertAsOneBand() {
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        try {
            java.util.function.Consumer<java.util.List<Runnable>> runAll = tasks -> {
                // As the reader's own pool does, the waiting thread runs what no thread has started, so
                // pieces that run pieces of their own cannot all wait on work queued behind them.
                java.util.List<java.util.concurrent.FutureTask<Void>> futures = new java.util.ArrayList<>();
                for (Runnable task : tasks) {
                    java.util.concurrent.FutureTask<Void> future = new java.util.concurrent.FutureTask<>(task, null);
                    pool.execute(future);
                    futures.add(future);
                }
                for (java.util.concurrent.FutureTask<Void> future : futures) {
                    future.run();
                    try {
                        future.get();
                    } catch (Exception exception) {
                        throw new IllegalStateException(exception);
                    }
                }
            };
            Random random = new Random(5);
            for (int type : TYPES) {
                BufferedImage image = noisy(type, 53, 611, random);
                GrayImages.Converted one = GrayImages.convert(image, true);
                GrayImages.Converted bands = GrayImages.convert(image, true, runAll);
                assertArrayEquals(one.gray().data, bands.gray().data, "type " + type + " gray");
                assertArrayEquals(one.zxing().data, bands.zxing().data, "type " + type + " zxing");
                assertArrayEquals(one.gray().data, GrayImages.convert(image, false, runAll).gray().data, "type " + type + " gray only");
            }
        } finally {
            pool.shutdown();
        }
    }

    @Test
    void withoutZxingOnlyTheLadderGrayIsBuilt() {
        BufferedImage image = noisy(BufferedImage.TYPE_3BYTE_BGR, 9, 9, new Random(1));
        GrayImages.Converted converted = GrayImages.convert(image, false);
        assertArrayEquals(perPixelGray(image), converted.gray().data);
        assertNull(converted.zxing());
    }

    private static void assertSame(BufferedImage image, String label) {
        GrayImages.Converted converted = GrayImages.convert(image, true);
        assertArrayEquals(perPixelGray(image), converted.gray().data, label + " gray");
        assertArrayEquals(new BufferedImageLuminanceSource(image).getMatrix(), converted.zxing().data, label + " zxing");
        assertArrayEquals(converted.zxing().data, GrayImages.original(image).data, label + " deferred");
        assertArrayEquals(perPixelGray(image), GrayImages.from(image).data, label + " from");
    }

    /**
     * The planes of {@link GrayImages#channels(BufferedImage)} from {@code getRGB} per pixel: the brightest and the
     * darkest channel, or null when fewer than 2% of the pixels spread their channels more than 40.
     */
    private static void assertSameChannels(BufferedImage image, String label) {
        int width = image.getWidth();
        int height = image.getHeight();
        byte[] bright = new byte[width * height];
        byte[] dark = new byte[width * height];
        long coloured = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int rgb = image.getRGB(x, y);
                int r = (rgb >>> 16) & 0xFF;
                int g = (rgb >>> 8) & 0xFF;
                int b = rgb & 0xFF;
                int high = Math.max(r, Math.max(g, b));
                int low = Math.min(r, Math.min(g, b));
                bright[y * width + x] = (byte) high;
                dark[y * width + x] = (byte) low;
                if (high - low > 40) {
                    coloured++;
                }
            }
        }
        GrayU8[] planes = GrayImages.channels(image);
        if (image.getType() == BufferedImage.TYPE_BYTE_GRAY || coloured < 0.02 * width * height) {
            assertNull(planes, label + " planes");
            return;
        }
        assertNotNull(planes, label + " planes");
        assertArrayEquals(bright, planes[0].data, label + " brightest channel");
        assertArrayEquals(dark, planes[1].data, label + " darkest channel");
    }

    /** The conversion before the row reader: getRGB per pixel, then 77/150/29 and alpha ignored. */
    private static byte[] perPixelGray(BufferedImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        byte[] out = new byte[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int rgb = image.getRGB(x, y);
                int r = (rgb >>> 16) & 0xFF;
                int g = (rgb >>> 8) & 0xFF;
                int b = rgb & 0xFF;
                out[y * width + x] = (byte) ((r * 77 + g * 150 + b * 29 + 128) >> 8);
            }
        }
        return out;
    }

    private static BufferedImage noisy(int type, int width, int height, Random random) {
        BufferedImage image = new BufferedImage(width, height, type);
        Graphics2D graphics = image.createGraphics();
        try {
            for (int i = 0; i < 40; i++) {
                graphics.setColor(new Color(random.nextInt(256), random.nextInt(256), random.nextInt(256), random.nextInt(256)));
                graphics.fillRect(random.nextInt(width), random.nextInt(height), 1 + random.nextInt(width), 1 + random.nextInt(height));
            }
        } finally {
            graphics.dispose();
        }
        for (int i = 0; i < width * height / 3; i++) {
            image.setRGB(random.nextInt(width), random.nextInt(height), random.nextInt());
        }
        return image;
    }
}
