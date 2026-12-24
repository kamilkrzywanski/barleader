/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PrintRepairTest {
    @Test
    void repairsDotsAtDifferentScales() {
        checkDots(10);
        checkDots(13);
    }

    private static void checkDots(int pitch) {
        double angle = 0.12;
        double radius = 0.28;
        var code = BarcodeWriter.encode(BarcodeType.DATA_MATRIX, "DM580052", WriteOptions.defaults().quietZone(0));
        var pixels = new byte[256 * 256];
        for (int y = 0; y < 256; y++) {
            for (int x = 0; x < 256; x++) {
                double u = (Math.cos(angle) * (x - 128) + Math.sin(angle) * (y - 128)) / pitch + code.width() * .5;
                double v = (Math.cos(angle) * (y - 128) - Math.sin(angle) * (x - 128)) / pitch + code.height() * .5;
                int col = (int) Math.floor(u);
                int row = (int) Math.floor(v);
                boolean dark = col >= 0 && row >= 0 && col < code.width() && row < code.height()
                        && code.isDark(col, row) && Math.hypot(u - col - .5, v - row - .5) < radius;
                pixels[x + y * 256] = (byte) (dark ? 30 : 222);
            }
        }
        var hits = BarcodeReader.sequential().read(pixels, 256, 256, ReadOptions.aggressive().timeBudgetMillis(Long.MAX_VALUE));
        assertEquals(1, hits.size());
        assertEquals("DM580052", hits.get(0).text());
        assertEquals("dm-print", hits.get(0).attempt());
    }

    @Test
    void skipsFlatAndOversizedFrames() {
        assertNull(PrintRepair.apply(new GrayU8(200, 200)));
        assertNull(PrintRepair.apply(new GrayU8(641, 200)));
    }

    @Test
    void whitePrintLinesCloseWithoutMovingTheSymbol() {
        var image = new GrayU8(160, 160);
        for (int y = 0; y < image.height; y++) {
            for (int x = 0; x < image.width; x++) {
                boolean ink = x >= 20 && x < 140 && y >= 20 && y < 140
                        && (x / 8 + y / 8) % 2 == 0 && x % 17 != 0;
                image.set(x, y, ink ? 0 : 255);
            }
        }
        var repaired = PrintRepair.apply(image);
        assertEquals(255, image.get(34, 36));
        assertEquals(0, repaired.get(34, 36));
        assertEquals(255, repaired.get(44, 36));
    }
}
