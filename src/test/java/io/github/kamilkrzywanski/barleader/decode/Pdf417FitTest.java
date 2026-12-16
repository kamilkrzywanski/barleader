/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.Barcode;
import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.BarcodeType;
import io.github.kamilkrzywanski.barleader.BarcodeWriter;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.Pdf417Options;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.WriteOptions;
import io.github.kamilkrzywanski.barleader.image.BinaryBitmap;
import io.github.kamilkrzywanski.barleader.image.GrayLuminanceSource;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PDF417 symbols whose ink spread, out of focus, on bent paper and truncated, as excise stamps and boarding
 * passes have them: {@link Pdf417Fit} reads them from the gray by their start pattern.
 */
class Pdf417FitTest {
    private static final String TEXT = "PDF417 read from the gray, column by column 0123456789";

    @Test
    void readsWholeAndTruncatedSymbols() {
        for (boolean truncated : new boolean[]{false, true}) {
            for (int degrees : new int[]{0, 5, 90, 184, 265}) {
                assertRead(new Photo(code(4, truncated), 3, degrees, 0, 0).blur(0.4), (truncated ? "truncated" : "whole") + " at " + degrees + "°");
            }
        }
    }

    /** Where the bars take half of the spaces beside them the scanning decoder measures other bars. */
    @Test
    void readsSpreadInk() {
        int byWidths = 0;
        for (double ink : new double[]{-0.3, 0.25, 0.3}) {
            for (int degrees : new int[]{0, 93, 180}) {
                Photo photo = new Photo(code(3, false), 4, degrees, ink, 0).blur(0.5);
                byWidths += Pdf417ScanningDecoder.read(BinaryBitmap.hybrid(new GrayLuminanceSource(photo.image)).getBlackMatrix().rows(), true).size();
                assertRead(photo, "ink " + ink + " at " + degrees + "°");
            }
        }
        assertTrue(byWidths <= 3, "the scanning decoder reads " + byWidths + " of 9 itself: the test shows nothing");
    }

    @Test
    void readsBentAndBlurredSymbols() {
        for (int degrees : new int[]{0, 88, 178}) {
            assertRead(new Photo(code(5, false), 3, degrees, 0, 4).blur(0.6), "at " + degrees + "°");
        }
    }

    /** The reader takes the step by itself, with and without findAll, and finds a symbol once. */
    @Test
    void theReaderReadsThem() {
        Photo photo = new Photo(code(3, true), 4, 3, 0.3, 0).blur(0.5);
        for (ReadOptions options : List.of(ReadOptions.fast(), ReadOptions.fast().findAll(true))) {
            List<BarcodeHit> hits = BarcodeReader.sequential()
                    .read(photo.image.data, photo.image.width, photo.image.height, options.timeBudgetMillis(Long.MAX_VALUE));
            assertEquals(List.of(TEXT), hits.stream().map(BarcodeHit::text).toList());
            assertEquals("pdf417-fit", hits.get(0).attempt());
        }
    }

    @Test
    void readsNothingInNoiseAndStartPatterns() {
        Random random = new Random(5);
        GrayU8 image = new GrayU8(500, 300);
        for (int i = 0; i < image.data.length; i++) {
            image.data[i] = (byte) (random.nextInt(9) * 28);
        }
        int[] bars = {8, 1, 1, 1, 1, 1, 1, 3};
        for (int y = 60; y < 240; y++) {
            int x = 80;
            for (int i = 0; i < bars.length; i++) {
                for (int k = 0; k < 4 * bars[i]; k++) {
                    image.set(x++, y, i % 2 == 0 ? 20 : 230);
                }
            }
        }
        assertEquals(List.of(), read(image));
        assertEquals(List.of(), read(new GrayU8(200, 200)));
    }

    private static Barcode code(int columns, boolean truncated) {
        return BarcodeWriter.encode(BarcodeType.PDF_417, TEXT, WriteOptions.defaults().quietZone(0)
                .pdf417(Pdf417Options.defaults().columns(columns).errorCorrection(3).rowHeight(3).truncated(truncated)));
    }

    private static List<Pdf417Fit.Found> read(GrayU8 image) {
        return Pdf417Fit.read(image, BinaryBitmap.hybrid(new GrayLuminanceSource(image)).getBlackMatrix(), List.of(), true);
    }

    private static void assertRead(Photo photo, String what) {
        List<Pdf417Fit.Found> found = read(photo.image);
        assertEquals(List.of(TEXT), found.stream().map(Pdf417Fit.Found::text).toList(), what);
        List<ImagePoint> corners = found.get(0).corners();
        // The writer leaves the place of what a truncated symbol lacks blank.
        int right = photo.truncated ? photo.code.width() - 34 : photo.code.width();
        int bottom = photo.code.height();
        double[][] expected = {photo.pixel(0, 0), photo.pixel(right, 0), photo.pixel(right, bottom), photo.pixel(0, bottom)};
        for (int i = 0; i < 4; i++) {
            double off = Math.hypot(corners.get(i).x() - expected[i][0], corners.get(i).y() - expected[i][1]);
            assertTrue(off < 4 * photo.module, what + ": corner " + i + " is " + off + " pixels off");
        }
        int turned = Math.floorMod(found.get(0).degrees() - photo.degrees + 180, 360) - 180;
        assertTrue(Math.abs(turned) <= 3, what + ": " + turned + "° off");
    }

    /** A symbol with modules of {@code module} pixels, turned by {@code degrees}, its bars wider by {@code ink} modules on each side, on paper that bulges by {@code bend} modules. */
    private static final class Photo {
        final Barcode code;
        final boolean truncated;
        final double module;
        final int degrees;
        private final double cos;
        private final double sin;
        private final int width;
        private final int height;
        GrayU8 image;

        Photo(Barcode code, double module, int degrees, double ink, double bend) {
            this.code = code;
            truncated = !code.isDark(code.width() - 1, 0);
            this.module = module;
            this.degrees = degrees;
            cos = Math.cos(Math.toRadians(degrees));
            sin = Math.sin(Math.toRadians(degrees));
            double w = (code.width() + 16) * module;
            double h = (code.height() + 16) * module;
            width = (int) (Math.abs(cos) * w + Math.abs(sin) * h);
            height = (int) (Math.abs(sin) * w + Math.abs(cos) * h);
            image = new GrayU8(width, height);
            for (int py = 0; py < height; py++) {
                for (int px = 0; px < width; px++) {
                    int dark = 0;
                    for (int part = 0; part < 9; part++) {
                        double x = px + (part % 3 + 0.5) / 3 - width / 2.0;
                        double y = py + (part / 3 + 0.5) / 3 - height / 2.0;
                        double u = (cos * x + sin * y) / module + code.width() / 2.0;
                        double v = (-sin * x + cos * y) / module + code.height() / 2.0 + bend * Math.sin(Math.PI * u / code.width());
                        boolean left = dark(u - Math.abs(ink), v);
                        boolean right = dark(u + Math.abs(ink), v);
                        dark += (ink < 0 ? left && right && dark(u, v) : left || right || dark(u, v)) ? 1 : 0;
                    }
                    image.set(px, py, 210 - 160 * dark / 9);
                }
            }
        }

        private boolean dark(double u, double v) {
            return u >= 0 && v >= 0 && u < code.width() && v < code.height() && code.isDark((int) u, (int) v);
        }

        double[] pixel(double u, double v) {
            double x = (u - code.width() / 2.0) * module;
            double y = (v - code.height() / 2.0) * module;
            return new double[]{cos * x - sin * y + width / 2.0, sin * x + cos * y + height / 2.0};
        }

        /** Spreads each point over a disc of {@code radius} modules, as a lens out of focus. */
        Photo blur(double radius) {
            double pixels = radius * module;
            int reach = (int) Math.ceil(pixels + 1);
            GrayU8 out = new GrayU8(width, height);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    double sum = 0;
                    double weights = 0;
                    for (int j = -reach; j <= reach; j++) {
                        for (int i = -reach; i <= reach; i++) {
                            double weight = Math.max(0, Math.min(1, pixels + 0.5 - Math.hypot(i, j)));
                            sum += weight * image.get(Math.max(0, Math.min(width - 1, x + i)), Math.max(0, Math.min(height - 1, y + j)));
                            weights += weight;
                        }
                    }
                    out.set(x, y, (int) Math.round(sum / weights));
                }
            }
            image = out;
            return this;
        }
    }
}
