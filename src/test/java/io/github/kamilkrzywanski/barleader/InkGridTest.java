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
