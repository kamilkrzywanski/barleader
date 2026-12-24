/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import com.google.zxing.oned.EAN13Writer;
import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SheetRowsTest {
    private static BarcodeHit label(String text, int y, boolean vertical) {
        var a = vertical ? new ImagePoint(y, 15) : new ImagePoint(15, y);
        var b = vertical ? new ImagePoint(y, 204) : new ImagePoint(204, y);
        return new BarcodeHit(text, Symbology.EAN_13, List.of(a, b), vertical ? 90 : 0, .8, "test");
    }

    @Test
    void scansSeveralLabelsAcrossOneRowAndInBothDirections() {
        var formats = Set.of(Symbology.EAN_13, Symbology.UPC_A);
        for (boolean vertical : List.of(false, true)) {
            GrayU8 image = new GrayU8(vertical ? 60 : 520, vertical ? 520 : 60);
            Arrays.fill(image.data, (byte) 245);
            for (int k = 0; k < 2; k++) {
                boolean[] bars = new EAN13Writer().encode(k == 0 ? "5901234123457" : "0036000291452");
                for (int i = 0; i < 190; i++) {
                    if (!bars[i / 2]) continue;
                    int x = k == 0 ? 30 + i : 475 - i;
                    for (int y = 8; y < 52; y++) {
                        image.set(vertical ? y : x, vertical ? x : y, 20);
                    }
                }
            }
            var extra = SheetRows.read(image, vertical, List.of(), formats, () -> false);
            assertEquals(2, extra.size());
            assertTrue(extra.stream().anyMatch(h -> h.symbology() == Symbology.EAN_13
                    && h.text().equals("5901234123457") && h.orientationDegrees() == (vertical ? 90 : 0)));
            assertTrue(extra.stream().anyMatch(h -> h.symbology() == Symbology.UPC_A
                    && h.text().equals("036000291452") && h.orientationDegrees() == (vertical ? 270 : 180)));
            assertTrue(SheetRows.read(image, vertical, extra, formats, () -> false).isEmpty());

            var onlyUpc = SheetRows.read(image, vertical, List.of(), Set.of(Symbology.UPC_A), () -> false);
            assertEquals(1, onlyUpc.size());
            assertEquals("036000291452", onlyUpc.get(0).text());
            var onlyEan = SheetRows.read(image, vertical, List.of(), Set.of(Symbology.EAN_13), () -> false);
            assertEquals(2, onlyEan.size());
            assertTrue(onlyEan.stream().anyMatch(h -> h.symbology() == Symbology.EAN_13
                    && h.text().equals("0036000291452")));
        }
    }

    @Test
    void thresholdsOnTheSameRowCountAsOneVote() {
        boolean[] bars = new EAN13Writer().encode("5901234123457");
        // Sampled rows are 1, 4 and 7. Only the taller image has three votes.
        for (int height : List.of(7, 8)) {
            var image = new GrayU8(240, height);
            Arrays.fill(image.data, (byte) 245);
            for (int y = 0; y < height; y++) {
                for (int i = 0; i < 190; i++) {
                    if (bars[i / 2]) image.set(25 + i, y, 20);
                }
            }
            var extra = SheetRows.read(image, false, List.of(), Set.of(Symbology.EAN_13), () -> false);
            assertEquals(height == 7 ? 0 : 1, extra.size());
        }
    }

    @Test
    void twoLinesRequireSeparationEvenIfTheirTextsDiffer() {
        for (boolean vertical : List.of(false, true)) {
            var a = label("4006381333931", 50, vertical);
            var b = label("5901234123457", 145, vertical);
            var frame = new GrayU8(220, 220);
            assertEquals(List.of(a), SheetRows.append(frame, List.of(a), List.of(b)));
            for (int i = 0; i < 220; i++) {
                for (int j = 90; j <= 100; j++) frame.set(vertical ? j : i, vertical ? i : j, 240);
            }
            assertEquals(List.of(a, b), SheetRows.append(frame, List.of(a), List.of(b)));
            assertEquals(List.of(a), SheetRows.append(frame, List.of(a), List.of(a)));
        }
    }

    @Test
    void requiresDifferentNumbersAlongOneAxis() {
        var a = label("4006381333931", 50, false);
        var b = label("5901234123457", 150, false);
        assertEquals(-1, SheetRows.axis(List.of(a, b, label(a.text(), 250, false))));
        assertEquals(-1, SheetRows.axis(List.of(a, b, label("5012345678900", 250, true))));
        assertEquals(0, SheetRows.axis(List.of(a, b, label("5012345678900", 250, false))));
    }

    @Test
    void checksForExpirationBetweenRows() {
        var image = new GrayU8(220, 220);
        Arrays.fill(image.data, (byte) 255);
        int[] checks = {0};
        assertTrue(SheetRows.read(image, false, List.of(), Set.of(Symbology.EAN_13),
                () -> ++checks[0] == 3).isEmpty());
        assertEquals(3, checks[0]);
    }
}
