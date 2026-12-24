/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.eval;

import io.github.kamilkrzywanski.barleader.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CoverageGridTest {
    private static final ReadOptions FAST = ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE);
    private static final BarcodeReader READER = BarcodeReader.sequential();

    // Centre row in a 96 dpi antialiased Ghostscript rendering of the generated PDF.
    private static final int[] ROW = {
            255, 255, 255, 255, 255, 255, 255, 68, 119, 119, 68, 255, 119, 0, 255,
            187, 0, 0, 255, 255, 255, 0, 0, 119, 68, 119, 68, 0, 0, 0,
            68, 119, 0, 187, 0, 0, 0, 0, 187, 0, 187, 68, 119, 68, 119,
            119, 0, 68, 119, 0, 0, 255, 187, 0, 255, 0, 187, 255, 255, 255,
            68, 0, 0, 119, 255, 119, 68, 119, 0, 0, 0, 255, 255, 0, 187,
            0, 187, 68, 119, 255, 255, 255, 255, 255, 255, 255
    };

    @Test
    void readsOriginalAndReversedEan8Coverage() {
        int w = ROW.length;
        int h = 50;
        byte[] image = new byte[w * h];
        for (boolean reversed : new boolean[]{false, true}) {
            for (int i = 0; i < image.length; i++) {
                image[i] = (byte) ROW[reversed ? w - 1 - i % w : i % w];
            }
            var codes = READER.read(image, w, h, FAST);
            assertEquals(1, codes.size());
            assertEquals("20332600", codes.get(0).text());
            assertEquals(Symbology.EAN_8, codes.get(0).symbology());
            var all = READER.read(image, w, h, FAST.findAll(true));
            assertEquals(1, all.size());
            assertEquals("20332600", all.get(0).text());
            assertTrue(READER.read(image, w, h, FAST.symbologies(Symbology.EAN_13)).isEmpty());
            assertTrue(READER.read(image, w, h, FAST.eanAddOn(EanAddOn.REQUIRE)).isEmpty());
        }
    }

    // Reversed ReportLab EAN-13, Ghostscript 96 dpi. Simulate a caption outside the middle band.
    @Test
    void acceptsReversedCaptionWithoutTrustingOneRow() {
        int[] row = {
                255, 255, 255, 255, 255, 255, 255, 255, 255, 255, 255, 255, 255, 255, 255,
                255, 255, 255, 255, 255, 255, 255, 255, 255, 255, 255, 119, 0, 187, 0,
                187, 0, 0, 187, 255, 0, 0, 119, 255, 68, 119, 255, 255, 119, 68,
                255, 187, 0, 0, 0, 187, 0, 187, 255, 68, 119, 68, 0, 0, 68,
                119, 0, 0, 255, 187, 0, 0, 255, 0, 0, 0, 187, 255, 68, 119,
                68, 68, 119, 68, 119, 0, 0, 255, 187, 0, 0, 187, 0, 0, 119,
                255, 68, 119, 255, 119, 0, 68, 255, 255, 187, 0, 187, 0, 187, 255,
                0, 187, 255, 255, 68, 0, 68, 119, 0, 68, 255, 187, 0, 187, 0,
                0, 0, 0, 187, 68, 119, 68, 119, 255, 255, 255, 255, 255, 255, 255,
                255, 255, 255, 255, 255, 255, 255, 255, 255, 255, 255, 255
        };
        int w = row.length;
        byte[] image = new byte[60 * w];
        java.util.Arrays.fill(image, (byte) 255);
        for (int y = 22; y < 39; y++) {
            for (int x = 0; x < w; x++) {
                image[y * w + x] = (byte) row[x];
            }
        }
        var hits = READER.read(image, w, 60, FAST);
        assertEquals(1, hits.size());
        assertEquals("5328421519471", hits.get(0).text());
        assertEquals("original-coverage", hits.get(0).attempt());
        image[24 * w + 5] = 0;
        assertTrue(READER.read(image, w, 60, FAST).stream().noneMatch(hit -> hit.attempt().equals("original-coverage")));
    }

    @Test
    void shiftsAllThreeSamplesAwayFromTheCaptionInEitherDirection() {
        int width = ROW.length;
        byte[] image = new byte[width * 60];
        for (boolean above : new boolean[]{true, false}) {
            java.util.Arrays.fill(image, (byte) 255);
            int start = above ? 16 : 29;
            for (int y = start; y < start + 16; y++) {
                for (int x = 0; x < width; x++) {
                    image[y * width + x] = (byte) ROW[x];
                }
            }
            var results = READER.read(image, width, 60, FAST);
            assertEquals(1, results.size());
            assertEquals("20332600", results.get(0).text());
            assertEquals("original-coverage", results.get(0).attempt());
        }
    }
}
