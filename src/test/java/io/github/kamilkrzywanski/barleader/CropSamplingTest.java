/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.image.PixelMap;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The crops of {@link BarSegments} and {@link LinearBand#bilinear(GrayU8, double, double)} give every
 * byte the sampler they replaced gave, kept here as the reference, whenever and on whichever thread a
 * crop is first read.
 */
class CropSamplingTest {

    @Test
    void bilinearAtAnyPoint() {
        Random random = new Random(3);
        int[][] sizes = {{1, 1}, {1, 9}, {9, 1}, {2, 2}, {37, 23}, {640, 480}};
        double[] special = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.0, 0.0, -1e-12,
                Double.MIN_VALUE, 1e300, -1e300};
        for (int[] size : sizes) {
            GrayU8 gray = random(size[0], size[1], random);
            for (int k = 0; k < 20_000; k++) {
                double x = -3 + random.nextDouble() * (size[0] + 6);
                double y = -3 + random.nextDouble() * (size[1] + 6);
                switch (k % 10) {
                    case 0 -> x = Math.floor(x);
                    case 1 -> y = Math.floor(y);
                    case 2 -> x = size[0] - 1 + (random.nextBoolean() ? 0 : Math.ulp((double) size[0]));
                    case 3 -> y = size[1] - 1 - (random.nextBoolean() ? 0 : Math.ulp((double) size[1]));
                    case 4 -> x = special[random.nextInt(special.length)];
                    case 5 -> y = special[random.nextInt(special.length)];
                    default -> { }
                }
                assertEquals(referenceBilinear(gray, x, y), LinearBand.bilinear(gray, x, y), x + ", " + y);
            }
        }
    }

    @Test
    void weighedMeanRoundsAsMathRound() {
        // every double within 200 of each whole number and half from 0 to 256, the largest below a
        // half among them, and random means
        for (int twice = 0; twice <= 512; twice++) {
            double at = twice / 2.0;
            double below = at;
            double above = at;
            for (int step = 0; step < 200; step++) {
                assertRoundsAsMathRound(below);
                assertRoundsAsMathRound(above);
                below = Math.nextDown(below);
                above = Math.nextUp(above);
            }
        }
        assertRoundsAsMathRound(0.49999999999999994);
        Random random = new Random(11);
        for (int k = 0; k < 2_000_000; k++) {
            assertRoundsAsMathRound(random.nextDouble() * 256);
        }
    }

    private static void assertRoundsAsMathRound(double value) {
        if (value >= 0) {
            assertEquals(Math.max(0, Math.min(255, (int) Math.round(value))), LinearBand.roundWeighed(value), "" + value);
        }
    }

    @Test
    void cropsInsidePartlyAndFullyOutside() {
        Random random = new Random(5);
        for (int k = 0; k < 400; k++) {
            int width = 1 + random.nextInt(k % 4 == 0 ? 8 : 700);
            int height = 1 + random.nextInt(k % 4 == 1 ? 8 : 500);
            GrayU8 gray = random(width, height, random);
            // centres inside, near the edges and far outside
            double spread = k % 3 == 0 ? 0.5 : k % 3 == 1 ? 1.2 : 4;
            double cx = width / 2.0 + (random.nextDouble() - 0.5) * width * spread;
            double cy = height / 2.0 + (random.nextDouble() - 0.5) * height * spread;
            double length = 4 + random.nextDouble() * 600;
            double tall = random.nextInt(10) == 0 ? random.nextDouble() * 2 : 1 + random.nextDouble() * 200;
            check(gray, quad(cx, cy, length, tall, random.nextDouble() * 2 * Math.PI, random.nextDouble() * 0.2 - 0.1));
        }
    }

    @Test
    void largeBoxesSampledMoreCoarsely() {
        Random random = new Random(9);
        GrayU8 gray = random(1500, 1100, random);
        // longer than MAX_WIDTH or taller than MAX_HEIGHT: each crop pixel the mean of four samples
        check(gray, quad(750, 550, 3000, 300, 0.3, 0));
        check(gray, quad(700, 500, 2500, 1300, 1.2, 0.02));
        check(gray, quad(1400, 1000, 5200, 40, 2.9, 0));
        check(gray, quad(-900, 300, 2700, 2600, 0.01, 0));
        check(gray, quad(750, 550, 2370, 1199.5, Math.PI / 2, 0));
    }

    @Test
    void degenerateAndNonFiniteQuads() {
        GrayU8 gray = random(200, 150, new Random(1));
        check(gray, new double[][]{{10, 10}, {20, 10}, {20, 30}, {10, 30}});
        check(gray, new double[][]{{10, 10}, {60, 10}, {60, 10}, {10, 10}});
        check(gray, new double[][]{{10, 10}, {60, 10}, {60, 10 + 1e-7}, {10, 10 + 1e-7}});
        check(gray, new double[][]{{1e300, 0}, {-1e300, 0}, {-1e300, 50}, {1e300, 50}});
        for (double bad : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            check(gray, new double[][]{{bad, 10}, {60, 10}, {60, 40}, {10, 40}});
            check(gray, new double[][]{{10, 10}, {60, bad}, {60, 40}, {10, 40}});
            check(gray, new double[][]{{10, 10}, {60, 10}, {60, 40}, {10, bad}});
        }
    }

    @Test
    void aCropIsSampledOnceHoweverManyThreadsAsk() throws Exception {
        GrayU8 gray = random(900, 700, new Random(17));
        for (int k = 0; k < 50; k++) {
            LinearBand.Crop crop = BarSegments.crop(gray, quad(450, 350, 500, 120, k * 0.1, 0));
            java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(8);
            java.util.List<java.util.concurrent.Future<GrayU8>> asked = new java.util.ArrayList<>();
            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
            try {
                for (int t = 0; t < 8; t++) {
                    asked.add(pool.submit(() -> {
                        start.await();
                        return crop.image();
                    }));
                }
                GrayU8 first = asked.get(0).get();
                for (java.util.concurrent.Future<GrayU8> image : asked) {
                    org.junit.jupiter.api.Assertions.assertSame(first, image.get());
                }
                assertArrayEquals(referenceCrop(gray, quad(450, 350, 500, 120, k * 0.1, 0)).image().data, first.data);
            } finally {
                pool.shutdown();
            }
        }
    }

    /** A box length by tall about (cx, cy), turned by angle, its far side sheared by shear of its length. */
    private static double[][] quad(double cx, double cy, double length, double tall, double angle, double shear) {
        double ux = Math.cos(angle), uy = Math.sin(angle);
        double vx = -uy, vy = ux;
        double ax = cx - ux * length / 2 - vx * tall / 2, ay = cy - uy * length / 2 - vy * tall / 2;
        double bx = ax + ux * length, by = ay + uy * length;
        double s = shear * length;
        return new double[][]{{ax, ay}, {bx, by}, {bx + vx * tall + ux * s, by + vy * tall + uy * s}, {ax + vx * tall + ux * s, ay + vy * tall + uy * s}};
    }

    private static GrayU8 random(int width, int height, Random random) {
        GrayU8 gray = new GrayU8(width, height);
        random.nextBytes(gray.data);
        return gray;
    }

    private static void check(GrayU8 gray, double[][] q) {
        LinearBand.Crop expected;
        try {
            expected = referenceCrop(gray, q);
        } catch (IllegalArgumentException e) {
            // a quad with a corner that is not finite makes an empty image either way
            assertEquals(e.getClass(), catching(() -> BarSegments.crop(gray, q)));
            return;
        }
        LinearBand.Crop crop = BarSegments.crop(gray, q);
        if (expected == null) {
            assertNull(crop);
            return;
        }
        assertNotNull(crop);
        // the size is known before the pixels are sampled
        assertEquals(expected.image().width, crop.width());
        assertEquals(expected.image().height, crop.height());
        assertEquals(expected.image().width, crop.image().width);
        assertEquals(expected.image().height, crop.image().height);
        assertArrayEquals(expected.image().data, crop.image().data);
        assertEquals(expected.degrees(), crop.degrees());
        int w = crop.image().width, h = crop.image().height;
        for (int[] p : new int[][]{{0, 0}, {w, 0}, {w, h}, {0, h}, {w / 2, h / 3}}) {
            assertEquals(expected.toSource().toSource(p[0], p[1]), crop.toSource().toSource(p[0], p[1]));
        }
    }

    private static Class<?> catching(Runnable run) {
        try {
            run.run();
            return null;
        } catch (RuntimeException e) {
            return e.getClass();
        }
    }

    // The sampler before it was rewritten, with BarSegments' END = 20, MAX_WIDTH = 2400, MAX_HEIGHT = 1200, MIN_HEIGHT = 12.

    static LinearBand.Crop referenceCrop(GrayU8 gray, double[][] q) {
        double ux = q[1][0] - q[0][0];
        double uy = q[1][1] - q[0][1];
        double vx = q[3][0] - q[0][0];
        double vy = q[3][1] - q[0][1];
        double along = Math.hypot(ux, uy);
        double tall = Math.hypot(vx, vy);
        if (along < 16 || tall < 1e-6) {
            return null;
        }
        double step = Math.max(1, Math.max((along + 2 * 20) / 2400, tall / 1200));
        double u0 = ux / along * step;
        double u1 = uy / along * step;
        double v0 = vx / tall * step;
        double v1 = vy / tall * step;
        int width = (int) Math.round(along / step + 2 * 20);
        int height = Math.max(12, (int) Math.round(tall / step));
        double originX = q[0][0] - 20 * u0 - (height - tall / step) / 2 * v0;
        double originY = q[0][1] - 20 * u1 - (height - tall / step) / 2 * v1;
        PixelMap toSource = (x, y) -> new ImagePoint(originX + u0 * x + v0 * y, originY + u1 * x + v1 * y);
        GrayU8 image = new GrayU8(width, height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                double sx = originX + u0 * x + v0 * y;
                double sy = originY + u1 * x + v1 * y;
                if (step == 1) {
                    image.set(x, y, referenceBilinear(gray, sx, sy));
                } else {
                    int sum = 0;
                    for (double dy = -0.25; dy <= 0.25; dy += 0.5) {
                        for (double dx = -0.25; dx <= 0.25; dx += 0.5) {
                            sum += referenceBilinear(gray, sx + u0 * dx + v0 * dy, sy + u1 * dx + v1 * dy);
                        }
                    }
                    image.set(x, y, (sum + 2) / 4);
                }
            }
        }
        int degrees = (int) Math.round(Math.toDegrees(Math.atan2(uy, ux)));
        return new LinearBand.Crop(image, toSource, Math.floorMod(degrees, 360));
    }

    static int referenceBilinear(GrayU8 source, double x, double y) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || x < 0 || y < 0
                || x > source.width - 1 || y > source.height - 1) {
            return 255;
        }
        int x0 = (int) Math.floor(x);
        int y0 = (int) Math.floor(y);
        int x1 = Math.min(x0 + 1, source.width - 1);
        int y1 = Math.min(y0 + 1, source.height - 1);
        double fractionX = x - x0;
        double fractionY = y - y0;
        double value = source.get(x0, y0) * (1 - fractionX) * (1 - fractionY)
                + source.get(x1, y0) * fractionX * (1 - fractionY)
                + source.get(x0, y1) * (1 - fractionX) * fractionY
                + source.get(x1, y1) * fractionX * fractionY;
        return Math.max(0, Math.min(255, (int) Math.round(value)));
    }
}
