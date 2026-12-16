/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.QrCode;
import io.github.kamilkrzywanski.barleader.QrErrorCorrection;
import io.github.kamilkrzywanski.barleader.QrOptions;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * QR codes out of focus, shaken and on bent paper that no black matrix of the detector gives right:
 * {@link QrFit} reads them from the gray.
 */
class QrFitTest {
    private static final String TEXT = "https://example.com/out/of/focus";

    @Test
    void readsCodesOutOfFocus() {
        int byDetector = 0;
        for (int version : new int[]{3, 5, 7}) {
            for (int degrees : new int[]{0, 17, 45, 100, 250}) {
                Photo photo = new Photo(code(version), 8, degrees).bend(0).defocus(0.9);
                byDetector += QrDetector.read(photo.image).size();
                assertRead(photo, "version " + version + " at " + degrees + "°");
            }
        }
        assertTrue(byDetector <= 5, "the detector reads " + byDetector + " of 15 itself: the test shows nothing");
    }

    @Test
    void readsShakenCodes() {
        for (int degrees : new int[]{0, 30, 200}) {
            Photo photo = new Photo(code(4), 7, degrees).bend(0).shake(1.7, 25);
            assertRead(photo, "at " + degrees + "°");
        }
    }

    @Test
    void readsCodesOnBentPaper() {
        for (int version : new int[]{4, 8}) {
            for (int degrees : new int[]{0, 60, 135}) {
                Photo photo = new Photo(code(version), 7, degrees).bend(1.1).defocus(0.5);
                assertRead(photo, "version " + version + " at " + degrees + "°");
            }
        }
    }

    /** The reader takes the step by itself, with and without findAll. */
    @Test
    void theReaderReadsThem() {
        Photo photo = new Photo(code(5), 8, 17).bend(0).defocus(0.9);
        for (ReadOptions options : List.of(ReadOptions.fast(), ReadOptions.fast().findAll(true), ReadOptions.aggressive())) {
            List<BarcodeHit> hits = BarcodeReader.sequential()
                    .read(photo.image.data, photo.image.width, photo.image.height, options.timeBudgetMillis(Long.MAX_VALUE));
            assertEquals(List.of(TEXT), hits.stream().map(BarcodeHit::text).toList());
            assertEquals("qr-fit", hits.get(0).attempt());
        }
    }

    /** Two codes on one photo: both with findAll, one without, as every read. */
    @Test
    void readsOneSymbolUnlessAskedForAll() {
        GrayU8 one = new Photo(code(5), 8, 17).bend(0).defocus(0.9).image;
        GrayU8 other = new Photo(QrCode.encode(TEXT + "/2", QrOptions.defaults().version(5)), 8, 17).bend(0).defocus(0.9).image;
        GrayU8 both = new GrayU8(one.width + other.width, Math.max(one.height, other.height));
        java.util.Arrays.fill(both.data, (byte) 210);
        for (int y = 0; y < both.height; y++) {
            for (int x = 0; x < both.width; x++) {
                GrayU8 from = x < one.width ? one : other;
                int at = x < one.width ? x : x - one.width;
                if (y < from.height) {
                    both.set(x, y, from.get(at, y));
                }
            }
        }
        for (ReadOptions options : List.of(ReadOptions.fast(), ReadOptions.aggressive())) {
            assertEquals(1, read(both, options).size());
            assertEquals(List.of(TEXT, TEXT + "/2"), read(both, options.findAll(true)).stream().map(BarcodeHit::text).sorted().toList());
        }
    }

    private static List<BarcodeHit> read(GrayU8 image, ReadOptions options) {
        return BarcodeReader.sequential().read(image.data, image.width, image.height, options.timeBudgetMillis(Long.MAX_VALUE));
    }

    /** A symbol already read is left alone. */
    @Test
    void leavesOutWhatIsRead() {
        Photo photo = new Photo(code(5), 8, 17).bend(0).defocus(0.6);
        TraceMatrix matrix = TraceMatrix.of(photo.image);
        List<QrDetector.Found> found = QrFit.read(photo.image, matrix, List.of(), true);
        assertEquals(1, found.size());
        assertEquals(List.of(), QrFit.read(photo.image, matrix, List.of(found.get(0).corners()), true));
    }

    @Test
    void readsNothingInNoiseAndFinders() {
        Random random = new Random(7);
        GrayU8 image = new GrayU8(400, 300);
        for (int i = 0; i < image.data.length; i++) {
            image.data[i] = (byte) (random.nextInt(8) * 30);
        }
        // Three finders as of one symbol, with noise between them.
        for (int[] at : new int[][]{{40, 40}, {200, 40}, {40, 200}}) {
            for (int y = 0; y < 63; y++) {
                for (int x = 0; x < 63; x++) {
                    int ring = Math.max(Math.abs(x / 7 - 4), Math.abs(y / 7 - 4));
                    image.set(at[0] + x, at[1] + y, ring <= 1 || ring == 3 ? 20 : 230);
                }
            }
        }
        TraceMatrix matrix = TraceMatrix.of(image);
        assertTrue(matrix.rings().size() >= 3);
        assertEquals(List.of(), QrFit.read(image, matrix, List.of(), true));
        assertEquals(List.of(), QrFit.read(new GrayU8(400, 300), TraceMatrix.of(new GrayU8(400, 300)), List.of(), true));
    }

    /** Modules blurred over those around them come back as they were, but for a few the error correction takes. */
    @Test
    void unblursModules() {
        Random random = new Random(3);
        QrPattern pattern = QrPattern.of(29);
        int n = pattern.known.length;
        double[][] modules = new double[n][n];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                modules[y][x] = pattern.known[y][x] != 0 ? pattern.known[y][x] : random.nextBoolean() ? 1 : -1;
            }
        }
        double[][] blurred = new double[n][n];
        int wrong = 0;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                for (int j = -1; j <= 1; j++) {
                    for (int i = -1; i <= 1; i++) {
                        double weight = (j == 0 ? 0.44 : 0.28) * (i == 0 ? 0.44 : 0.28);
                        blurred[y][x] += weight * modules[Math.max(0, Math.min(n - 1, y + j))][Math.max(0, Math.min(n - 1, x + i))];
                    }
                }
                blurred[y][x] += 0.02 * random.nextGaussian();
                wrong += blurred[y][x] * modules[y][x] < 0 ? 1 : 0;
            }
        }
        assertTrue(wrong > 100, "only " + wrong + " modules are wrong before");
        double[][] sharp = QrUnblur.sharpened(blurred, pattern.known, null, 1);
        assertNotNull(sharp);
        double[][] unblurred = QrUnblur.unblurred(blurred, pattern.known, sharp, 1);
        assertNotNull(unblurred);
        int left = 0;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                left += modules[y][x] == unblurred[y][x] ? 0 : 1;
            }
        }
        assertTrue(20 * left <= wrong, left + " of " + wrong + " modules are still wrong");
    }

    private static QrCode code(int version) {
        return QrCode.encode(TEXT, QrOptions.defaults().version(version).errorCorrection(version < 4 ? QrErrorCorrection.M : QrErrorCorrection.Q));
    }

    private static void assertRead(Photo photo, String what) {
        List<QrDetector.Found> found = QrFit.read(photo.image, TraceMatrix.of(photo.image), List.of(), true);
        assertEquals(List.of(TEXT), found.stream().map(QrDetector.Found::text).toList(), what);
        List<ImagePoint> corners = found.get(0).corners();
        int n = photo.code.size();
        double[][] expected = {photo.pixel(0, 0), photo.pixel(n, 0), photo.pixel(n, n), photo.pixel(0, n)};
        for (int i = 0; i < 4; i++) {
            double off = Math.hypot(corners.get(i).x() - expected[i][0], corners.get(i).y() - expected[i][1]);
            assertTrue(off < 2 * photo.module, what + ": corner " + i + " is " + off + " pixels off");
        }
    }

    /** A code with modules of {@code module} pixels, turned by {@code degrees}. */
    private static final class Photo {
        final QrCode code;
        final double module;
        private final double cos;
        private final double sin;
        private final int side;
        GrayU8 image;

        Photo(QrCode code, double module, int degrees) {
            this.code = code;
            this.module = module;
            cos = Math.cos(Math.toRadians(degrees));
            sin = Math.sin(Math.toRadians(degrees));
            side = (int) ((code.size() + 8) * module * 1.45);
        }

        double[] pixel(double u, double v) {
            double x = (u - code.size() / 2.0) * module;
            double y = (v - code.size() / 2.0) * module;
            return new double[]{cos * x - sin * y + side / 2.0, sin * x + cos * y + side / 2.0};
        }

        /** Draws it on paper that bulges, so that the middle of each row lies up to {@code modules} off the line between its ends. */
        Photo bend(double modules) {
            int n = code.size();
            image = new GrayU8(side, side);
            for (int py = 0; py < side; py++) {
                for (int px = 0; px < side; px++) {
                    int ink = 0;
                    for (int part = 0; part < 9; part++) {
                        double x = px + (part % 3 + 0.5) / 3 - side / 2.0;
                        double y = py + (part / 3 + 0.5) / 3 - side / 2.0;
                        double u = (cos * x + sin * y) / module + n / 2.0;
                        double v = (-sin * x + cos * y) / module + n / 2.0 + modules * Math.sin(Math.PI * u / n);
                        int column = (int) Math.floor(u);
                        int row = (int) Math.floor(v);
                        ink += column >= 0 && row >= 0 && column < n && row < n && code.isDark(column, row) ? 1 : 0;
                    }
                    image.set(px, py, 210 - 160 * ink / 9);
                }
            }
            return this;
        }

        /** Spreads each point over a disc of {@code radius} modules, as a lens out of focus. */
        Photo defocus(double radius) {
            int reach = (int) Math.ceil(radius * module + 1);
            return spread(reach, (x, y) -> Math.max(0, Math.min(1, radius * module + 0.5 - Math.hypot(x, y))));
        }

        /** Spreads each point over a line of {@code length} modules at {@code degrees}. */
        Photo shake(double length, int degrees) {
            double alongX = Math.cos(Math.toRadians(degrees));
            double alongY = Math.sin(Math.toRadians(degrees));
            int reach = (int) Math.ceil(length * module / 2 + 1);
            return spread(reach, (x, y) -> Math.abs(x * alongX + y * alongY) > length * module / 2
                    ? 0 : Math.max(0, 1 - Math.abs(y * alongX - x * alongY)));
        }

        private Photo spread(int reach, java.util.function.DoubleBinaryOperator weight) {
            GrayU8 out = new GrayU8(side, side);
            double[][] weights = new double[2 * reach + 1][2 * reach + 1];
            double total = 0;
            for (int j = -reach; j <= reach; j++) {
                for (int i = -reach; i <= reach; i++) {
                    weights[j + reach][i + reach] = weight.applyAsDouble(i, j);
                    total += weights[j + reach][i + reach];
                }
            }
            for (int y = 0; y < side; y++) {
                for (int x = 0; x < side; x++) {
                    double sum = 0;
                    for (int j = -reach; j <= reach; j++) {
                        for (int i = -reach; i <= reach; i++) {
                            sum += weights[j + reach][i + reach]
                                    * image.get(Math.max(0, Math.min(side - 1, x + i)), Math.max(0, Math.min(side - 1, y + j)));
                        }
                    }
                    out.set(x, y, (int) Math.round(sum / total));
                }
            }
            image = out;
            return this;
        }
    }
}
