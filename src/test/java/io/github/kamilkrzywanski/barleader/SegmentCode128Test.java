/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.oned.Code128Writer;
import io.github.kamilkrzywanski.barleader.decode.Code128Fit;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SegmentCode128Test {
    private record Label(GrayU8 image, String text, String id) {
    }

    private static BitMatrix encode(String text) {
        return new Code128Writer().encode(text, BarcodeFormat.CODE_128, 1, 1, Map.of(EncodeHintType.MARGIN, 24));
    }

    private static void replaceCheck(BitMatrix bars, String text) {
        String last = text.endsWith("L") ? "M" : text.endsWith("1") ? "2" : "1";
        var other = encode(text.substring(0, text.length() - 1) + last);
        assertEquals(bars.getWidth(), other.getWidth());
        int end = bars.getWidth() - 12 - 13; // quiet zone and stop
        int changed = 0;
        for (int x = end - 11; x < end; x++) {
            if (other.get(x, 0) != bars.get(x, 0)) {
                bars.flip(x, 0);
                changed++;
            }
        }
        assertTrue(changed > 0);
    }

    // Fixed examples from a sweep of narrow labels at different angles and subpixel phases.
    private static Label make(int index, boolean damaged) {
        Random random = new Random(2152451377L + index * 9929L);
        int group = index % 4;
        StringBuilder text = new StringBuilder(group == 2 ? "AX" : "");
        int pairs = switch (group) {
            case 0 -> 5;
            case 1 -> 9;
            case 2 -> 4;
            default -> throw new IllegalArgumentException();
        };
        for (int p = 0; p < pairs; p++) {
            text.append(10 + random.nextInt(90));
        }
        if (group == 2) {
            text.append("PL");
        }
        String payload = (group == 1 ? "\u00f1" : "") + text;
        var bars = encode(payload);
        if (damaged) {
            replaceCheck(bars, payload);
        }

        double angle = random.nextDouble() * 2 * Math.PI;
        double pitch = .65 + random.nextDouble() * .82;
        double blur = .075 + random.nextDouble() * .16;
        int halfHeight = 9 + random.nextInt(25);
        double cx = 164 + random.nextDouble() * 12;
        double cy = 150 + random.nextDouble() * 16;
        double shear = (random.nextDouble() - .5) * .24;
        double cos = StrictMath.cos(angle);
        double sin = StrictMath.sin(angle);
        int dark = 25 + random.nextInt(70);
        var image = new GrayU8(340, 316);
        for (int y = 0; y < image.height; y++) {
            for (int x = 0; x < image.width; x++) {
                double along = (x - cx) * cos + (y - cy) * sin;
                double across = -(x - cx) * sin + (y - cy) * cos;
                int ink = 0;
                if (Math.abs(across) < halfHeight && Math.abs(along) < 155) {
                    for (int j = -4; j <= 4; j++) {
                        double u = (along + across * shear + blur * j) / pitch;
                        int module = (int) Math.floor(u + bars.getWidth() * .5);
                        if (module >= 0 && module < bars.getWidth() && bars.get(module, 0)) {
                            ink++;
                        }
                    }
                }
                int value = 220 - (220 - dark) * ink / 9;
                // Other printing above and below the bars.
                if (Math.abs(across) > halfHeight + 12 && Math.abs(across) < halfHeight + 20
                        && Math.abs(along) < 95 && (int) (along + 120) % 7 < 3) {
                    value = 65;
                }
                image.set(x, y, Math.max(0, Math.min(255, value + random.nextInt(25) - 12)));
            }
        }
        return new Label(image, text.toString(), group == 1 ? "]C1" : "]C0");
    }

    private final BarcodeReader reader = BarcodeReader.sequential();
    private final ReadOptions fast = ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE);

    @Test
    void readsTiltedSmallSymbolsOnTheOriginalFrame() {
        for (int seed : new int[]{0, 1, 9}) {
            Label label = make(seed, false);
            var im = label.image();
            for (boolean all : new boolean[]{true, false}) {
                var out = reader.read(im.data, im.width, im.height, fast.findAll(all));
                assertEquals(1, out.size());
                var hit = out.get(0);
                assertEquals(label.text(), hit.text());
                assertEquals(Symbology.CODE_128, hit.symbology());
                assertEquals(label.id(), hit.details().identifier());
                assertEquals("code128-segment", hit.attempt());
                assertEquals(2, hit.corners().size());
                double x = (hit.corners().get(0).x() + hit.corners().get(1).x()) / 2;
                double y = (hit.corners().get(0).y() + hit.corners().get(1).y()) / 2;
                assertTrue(Math.hypot(x - 170, y - 158) < 40);
            }
        }
    }

    @Test
    void rejectsWrongNumbersEvenIfTwoBandsAgree() {
        for (int seed : new int[]{1609, -2601, -6502, -6829, -11888, -9301}) {
            var im = make(Math.abs(seed), seed < 0).image();
            int tested = 0;
            for (var c : BarSegments.find(im, 4)) {
                if (c.width() >= 90 && c.width() <= 350 && c.height() >= 16 && c.height() <= 96
                        && c.width() >= 2 * c.height()) {
                    tested++;
                    assertNull(Code128Fit.segment(c.image(), im, c.toSource(), () -> false));
                }
            }
            assertTrue(tested > 0, "seed " + seed);
        }
    }

    @Test
    void keepsSearchingAfterABandMisreadsTheFnc1AndData() {
        var label = make(51905, false);
        var im = label.image();
        var quick = ReadOptions.quick().timeBudgetMillis(Long.MAX_VALUE);
        assertTrue(reader.read(im.data, im.width, im.height, quick).isEmpty());
        for (boolean all : new boolean[]{true, false}) {
            var out = reader.read(im.data, im.width, im.height, fast.findAll(all));
            assertEquals(1, out.size());
            assertEquals(Symbology.CODE_128, out.get(0).symbology());
            assertEquals(label.text(), out.get(0).text());
            assertEquals("]C1", out.get(0).details().identifier());
        }
    }

    @Test
    void rejectsShorterSymbolsInsideAContinuedPrint() {
        // The last one looks like an EAN-8 on two rows. All have a bad Code 128 check.
        for (int seed : new int[]{51053, 51437, 51817, 52085}) {
            var bad = make(seed, true).image();
            var valid = make(seed, false);
            var im = valid.image();
            for (boolean all : new boolean[]{true, false}) {
                var options = fast.findAll(all);
                assertTrue(reader.read(bad.data, bad.width, bad.height, options).isEmpty(), "seed " + seed);
                var out = reader.read(im.data, im.width, im.height, options);
                assertEquals(1, out.size(), "seed " + seed);
                assertEquals(valid.text(), out.get(0).text());
                assertEquals(valid.id(), out.get(0).details().identifier());
            }
        }
    }

    @Test
    void respectsTheFormatListAndCancellation() {
        var im = make(1, false).image();
        var out = reader.read(im.data, im.width, im.height, fast.symbologies(Symbology.EAN_13));
        assertTrue(out.isEmpty());
        var boxes = BarSegments.find(im, 4);
        assertFalse(boxes.isEmpty());
        for (var c : boxes) {
            assertNull(Code128Fit.segment(c.image(), im, c.toSource(), () -> true));
        }
    }
}
