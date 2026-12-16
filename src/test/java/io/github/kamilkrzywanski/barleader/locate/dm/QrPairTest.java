/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.QrCode;
import io.github.kamilkrzywanski.barleader.QrErrorCorrection;
import io.github.kamilkrzywanski.barleader.QrOptions;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * QR codes with one finder pattern gone, behind a stain or past the edge of the image, turned and seen at
 * an angle: {@link QrPair} reads them from the two that are left, where the detector wants three.
 */
class QrPairTest {
    private static final String TEXT = "https://example.com/two/finders";

    /** A finder to destroy: the top left, the top right and the bottom left one, in modules from the far side or the near. */
    private static final boolean[][] FINDERS = {{false, false}, {true, false}, {false, true}};

    @Test
    void readsACodeWithOneFinderStained() {
        for (int version : new int[]{1, 2, 5, 8, 12}) {
            QrCode code = QrCode.encode(text(version), QrOptions.defaults().version(version).errorCorrection(level(version)));
            for (boolean[] finder : FINDERS) {
                for (int degrees : new int[]{0, 20, 45, 110, 200, 290}) {
                    View view = new View(code, 5, degrees, 0.00035);
                    String what = "version " + version + " at " + degrees + "°, finder " + (finder[0] ? "right" : "left") + (finder[1] ? " bottom" : " top");
                    List<QrDetector.Found> found = QrDetector.read(view.image(finder, true));
                    assertEquals(1, found.size(), what);
                    assertEquals(text(version), found.get(0).text(), what);
                    view.assertCorners(found.get(0).corners(), what);
                }
            }
        }
    }

    @Test
    void readsACodeWhoseFinderTheImageCutsOff() {
        QrCode code = QrCode.encode(TEXT, QrOptions.defaults().version(7).errorCorrection(QrErrorCorrection.H));
        for (boolean[] finder : FINDERS) {
            View view = new View(code, 5, 45, 0);
            GrayU8 image = view.image(new boolean[2], false);
            double[] at = view.pixel(finder[0] ? code.size() - 3.5 : 3.5, finder[1] ? code.size() - 3.5 : 3.5);
            List<QrDetector.Found> found = QrDetector.read(cutAt(image, at));
            assertEquals(1, found.size());
            assertEquals(TEXT, found.get(0).text());
        }
    }

    @Test
    void readsNothingWithTwoFindersStained() {
        QrCode code = QrCode.encode(TEXT, QrOptions.defaults().version(5).errorCorrection(QrErrorCorrection.H));
        GrayU8 image = new View(code, 5, 20, 0).image(FINDERS[1], true);
        GrayU8 other = new View(code, 5, 20, 0).image(FINDERS[2], true);
        for (int y = 0; y < image.height; y++) {
            for (int x = 0; x < image.width; x++) {
                image.set(x, y, Math.max(image.get(x, y), other.get(x, y)));
            }
        }
        assertEquals(List.of(), QrDetector.read(image));
    }

    /** Two codes side by side, each without the finder nearest to the other: four finders, of which two pairs belong together. */
    @Test
    void readsTwoCodesThatLackAFinderEach() {
        GrayU8 left = new View(QrCode.encode(TEXT + 1, QrOptions.defaults().errorCorrection(QrErrorCorrection.H)), 5, 10, 0).image(FINDERS[1], true);
        GrayU8 right = new View(QrCode.encode(TEXT + 2, QrOptions.defaults().errorCorrection(QrErrorCorrection.H)), 5, 10, 0).image(FINDERS[0], true);
        GrayU8 both = new GrayU8(left.width + right.width, left.height);
        for (int y = 0; y < both.height; y++) {
            for (int x = 0; x < both.width; x++) {
                both.set(x, y, x < left.width ? left.get(x, y) : right.get(x - left.width, y));
            }
        }
        List<String> read = QrDetector.read(both).stream().map(QrDetector.Found::text).sorted().toList();
        assertEquals(List.of(TEXT + 1, TEXT + 2), read);
    }

    private static String text(int version) {
        return version == 1 ? "TWO FINDERS" : version == 2 ? "example.com/2finders" : TEXT;
    }

    private static QrErrorCorrection level(int version) {
        return version == 1 ? QrErrorCorrection.Q : version == 2 ? QrErrorCorrection.M : QrErrorCorrection.H;
    }

    /** {@code image} up to the nearer side through {@code at}. */
    private static GrayU8 cutAt(GrayU8 image, double[] at) {
        int x0 = 0;
        int y0 = 0;
        int x1 = image.width;
        int y1 = image.height;
        double left = at[0];
        double right = image.width - at[0];
        double top = at[1];
        double bottom = image.height - at[1];
        double least = Math.min(Math.min(left, right), Math.min(top, bottom));
        if (least == left) {
            x0 = (int) at[0];
        } else if (least == right) {
            x1 = (int) at[0];
        } else if (least == top) {
            y0 = (int) at[1];
        } else {
            y1 = (int) at[1];
        }
        GrayU8 out = new GrayU8(x1 - x0, y1 - y0);
        for (int y = 0; y < out.height; y++) {
            for (int x = 0; x < out.width; x++) {
                out.set(x, y, image.get(x0 + x, y0 + y));
            }
        }
        return out;
    }

    /** A code with modules of {@code module} pixels turned by {@code degrees} and leaning back by {@code lean}. */
    private static final class View {
        final QrCode code;
        final double module;
        final double cos;
        final double sin;
        final double lean;
        final int side;

        View(QrCode code, double module, int degrees, double lean) {
            this.code = code;
            this.module = module;
            this.cos = Math.cos(Math.toRadians(degrees));
            this.sin = Math.sin(Math.toRadians(degrees));
            this.lean = lean;
            this.side = (int) ((code.size() + 8) * module * 1.5);
        }

        double[] pixel(double u, double v) {
            double s = (u - code.size() / 2.0) * module;
            double t = (v - code.size() / 2.0) * module;
            double x = cos * s - sin * t;
            double y = sin * s + cos * t;
            double depth = 1 + lean * y;
            return new double[]{x / depth + side / 2.0, y / depth + side / 2.0};
        }

        /** The image, with the finder {@code finder} under a light stain when {@code stained}. */
        GrayU8 image(boolean[] finder, boolean stained) {
            int n = code.size();
            GrayU8 out = new GrayU8(side, side);
            double stainU = finder[0] ? n - 3.5 : 3.5;
            double stainV = finder[1] ? n - 3.5 : 3.5;
            for (int py = 0; py < side; py++) {
                for (int px = 0; px < side; px++) {
                    int ink = 0;
                    for (int part = 0; part < 9; part++) {
                        double x = px + (part % 3 + 0.5) / 3 - side / 2.0;
                        double y = py + (part / 3 + 0.5) / 3 - side / 2.0;
                        // The inverse of the lean: y / (1 + lean y) = y0 gives y = y0 / (1 - lean y0).
                        double flatY = y / (1 - lean * y);
                        double flatX = x * (1 + lean * flatY);
                        double u = (cos * flatX + sin * flatY) / module + n / 2.0;
                        double v = (-sin * flatX + cos * flatY) / module + n / 2.0;
                        int column = (int) Math.floor(u);
                        int row = (int) Math.floor(v);
                        boolean stain = stained && Math.hypot(u - stainU, v - stainV) < 3;
                        if (!stain && column >= 0 && row >= 0 && column < n && row < n && code.isDark(column, row)) {
                            ink++;
                        }
                    }
                    out.set(px, py, 225 - 190 * ink / 9);
                }
            }
            return out;
        }

        void assertCorners(List<ImagePoint> corners, String what) {
            int n = code.size();
            double[][] expected = {pixel(0, 0), pixel(n, 0), pixel(n, n), pixel(0, n)};
            for (int i = 0; i < 4; i++) {
                double off = Math.hypot(corners.get(i).x() - expected[i][0], corners.get(i).y() - expected[i][1]);
                assertTrue(off < 1.5 * module, what + ", corner " + i + " is " + off + " pixels off");
            }
        }
    }
}
