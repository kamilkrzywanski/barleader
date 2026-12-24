/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InkGridTest {
    private static final int WIDTH = 299;
    private static final int HEIGHT = 159;
    private static final ReadOptions FAST = ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE);

    @Test
    void neighbouringRowsCannotOverwriteTheGridWithTheSameWrongUpc() {
        // Both Poppler and Ghostscript fill every pixel touched by ink at 240 dpi
        // with vector antialiasing off. Whole-pixel rows repeatedly read a different UPC.
        check(BarcodeType.EAN_13, "5874037907589", false);
        check(BarcodeType.EAN_13, "4582087318200", false);
        check(BarcodeType.EAN_13, "4582087318200", true);
    }

    @Test
    void recognisesTheShortGridAndPreservesTheRequestedFormat() {
        check(BarcodeType.EAN_8, "96385074", false);
        check(BarcodeType.UPC_A, "036000291452", true);
        byte[] image = raster(BarcodeType.EAN_13, "5874037907589", false);
        var reader = BarcodeReader.sequential();
        assertTrue(reader.read(image, WIDTH, HEIGHT, FAST.eanAddOn(EanAddOn.REQUIRE)).isEmpty());
        assertTrue(reader.read(image, WIDTH, HEIGHT, FAST.symbologies(Symbology.EAN_8)).isEmpty());
    }

    @Test
    void toleratesSmallEdgeRoundingInPdfium() {
        // Alternating white and black run lengths from ReportLab labels
        // rasterized by PDFium. Each previously returned another valid GTIN.
        checkRuns(Symbology.EAN_13, "7252064627133",
                42, 3, 1, 3, 3, 3, 3, 5, 1, 7, 3, 3, 3, 3, 3, 5, 2,
                3, 3, 7, 1, 3, 1, 9, 3, 7, 1, 3, 1, 3, 1, 3, 2, 3,
                1, 3, 7, 5, 1, 5, 3, 3, 5, 3, 3, 5, 3, 5, 2, 3, 7,
                3, 1, 3, 7, 3, 1, 3, 1, 3, 55);
        checkRuns(Symbology.UPC_A, "194192081852",
                45, 3, 1, 3, 4, 5, 3, 3, 5, 3, 1, 5, 1, 3, 5, 5, 4,
                5, 3, 3, 5, 3, 1, 5, 3, 3, 4, 5, 1, 3, 1, 3, 1, 7,
                3, 3, 1, 3, 3, 3, 6, 5, 3, 5, 1, 3, 3, 3, 5, 3, 3,
                7, 2, 5, 1, 5, 3, 3, 1, 3, 35);
        checkRuns(Symbology.EAN_8, "51417994",
                66, 3, 1, 3, 3, 7, 2, 3, 3, 3, 1, 7, 3, 3, 2, 7,
                3, 3, 5, 3, 1, 3, 1, 3, 2, 3, 3, 5, 3, 5, 5, 3,
                2, 3, 3, 5, 3, 3, 5, 5, 2, 3, 1, 3, 38);
    }

    @Test
    void doesNotWidenTheDistanceBetweenEdgesOfTheSameKind() {
        // Four perturbed edges. Relaxing all pairs produces a different,
        // checksum-valid GTIN before the scan line can recover the original.
        checkRuns(Symbology.EAN_13, "1951774858849",
                20, 3, 2, 3, 5, 3, 1, 6, 1, 4, 7, 3, 1, 4, 4, 6, 1,
                7, 1, 6, 3, 3, 6, 3, 3, 8, 1, 3, 1, 3, 1, 3, 2, 3,
                3, 3, 6, 3, 3, 7, 2, 3, 3, 3, 5, 4, 3, 3, 6, 3, 1,
                7, 4, 7, 1, 3, 4, 3, 1, 3, 22);
    }

    private static void checkRuns(Symbology type, String expected, int... runs) {
        int width = Arrays.stream(runs).sum();
        byte[] image = new byte[width * 80];
        int pos = 0;
        for (int i = 0; i < runs.length; i++) {
            Arrays.fill(image, pos, pos + runs[i], (byte) (i % 2 == 0 ? 255 : 0));
            pos += runs[i];
        }
        for (int y = 1; y < 80; y++) {
            System.arraycopy(image, 0, image, y * width, width);
        }
        var hits = BarcodeReader.sequential().read(image, width, 80, FAST);
        assertEquals(1, hits.size());
        assertEquals(expected, hits.get(0).text());
        assertEquals(type, hits.get(0).symbology());
    }

    private static void check(BarcodeType type, String text, boolean reverse) {
        var image = raster(type, text, reverse);
        var hits = BarcodeReader.sequential().read(image, WIDTH, HEIGHT, FAST);
        assertEquals(1, hits.size(), text);
        assertEquals(type.name(), hits.get(0).symbology().name());
        assertEquals(text, hits.get(0).text());
        assertEquals("original-ink-grid", hits.get(0).attempt());
    }

    private static byte[] raster(BarcodeType type, String text, boolean reverse) {
        var code = BarcodeWriter.encode(type, text, WriteOptions.defaults().quietZone(0));
        double pitch = 0.28 * 240 / 25.4;
        byte[] image = new byte[WIDTH * HEIGHT];
        Arrays.fill(image, (byte) 255);
        for (int m = 0; m < code.width(); m++) {
            if (code.isDark(m, 0)) {
                int left = (int) Math.floor((11 + m) * pitch);
                int right = (int) Math.ceil((12 + m) * pitch);
                for (int y = 5; y < HEIGHT - 5; y++) {
                    int start = y * WIDTH + (reverse ? WIDTH - right : left);
                    Arrays.fill(image, start, start + right - left, (byte) 0);
                }
            }
        }
        return image;
    }
}
