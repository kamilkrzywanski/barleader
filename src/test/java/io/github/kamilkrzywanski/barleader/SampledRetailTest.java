/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SampledRetailTest {
    @Test
    void theFullGridDisambiguatesAliasedDigitsInBothDirections() {
        for (String text : new String[]{"76700767", "97014874"}) {
            var code = BarcodeWriter.encode(BarcodeType.EAN_8, text, WriteOptions.defaults().quietZone(0));
            double pitch = text.startsWith("7") ? 1.1989863942516128 : 1.2107263166060445;
            for (boolean reverse : new boolean[]{false, true}) {
                byte[] pixels = new byte[288 * 96];
                for (int i = 0; i < pixels.length; i++) {
                    int x = reverse ? 287 - i % 288 : i % 288;
                    int u = (int) Math.floor((x - 144) / pitch + 33.5);
                    pixels[i] = (byte) (u >= 0 && u < 67 && code.isDark(u, 0) ? 40 : 220);
                }
                var hits = BarcodeReader.sequential().read(pixels, 288, 96, ReadOptions.fast());
                assertEquals(1, hits.size());
                assertEquals(text, hits.get(0).text());
                assertEquals(Symbology.EAN_8, hits.get(0).symbology());
                assertEquals(reverse, hits.get(0).orientationDegrees() == 180);
                assertTrue(hits.get(0).corners().get(0).x() < hits.get(0).corners().get(1).x());
            }
        }
    }

    @Test
    void narrowEan13UsesParityAndTheFullGridTogether() {
        var random = new java.util.Random(987654321L * 701887);
        var code = BarcodeWriter.encode(BarcodeType.EAN_13,
                Long.toString(100_000_000_000L + random.nextLong(900_000_000_000L)), WriteOptions.defaults().quietZone(0));
        double pitch = 1.02 + random.nextDouble() * 0.65;
        double center = 104 + random.nextDouble();
        byte[] pixels = new byte[208 * 80];
        for (int i = 0; i < pixels.length; i++) {
            int u = (int) Math.floor((i % 208 - center) / pitch + 47.5);
            boolean dark = i / 208 >= 9 && i / 208 < 71 && u >= 0 && u < 95 && code.isDark(u, 0);
            pixels[i] = (byte) ((dark ? 30 : 230) + random.nextInt(15) - 7);
        }
        var reader = BarcodeReader.sequential();
        var hits = reader.read(pixels, 208, 80, ReadOptions.fast());
        assertEquals(1, hits.size());
        assertEquals("3048344072519", hits.get(0).text());
        assertEquals(Symbology.EAN_13, hits.get(0).symbology());
        assertTrue(reader.read(pixels, 208, 80, ReadOptions.fast().eanAddOn(EanAddOn.REQUIRE)).isEmpty());
        assertTrue(reader.read(pixels, 208, 80, ReadOptions.fast().symbologies(Symbology.UPC_A)).isEmpty());
    }

    @Test
    void leadingZeroFollowsTheRequestedFormat() {
        var code = BarcodeWriter.encode(BarcodeType.UPC_A, "03600029145", WriteOptions.defaults().quietZone(0));
        byte[] pixels = new byte[160 * 48];
        for (int i = 0; i < pixels.length; i++) {
            int u = (int) Math.floor((i % 160 - 18) / 1.24);
            pixels[i] = (byte) (u >= 0 && u < 95 && code.isDark(u, 0) ? 0 : 255);
        }
        var reader = BarcodeReader.sequential();
        for (var format : new Symbology[]{Symbology.UPC_A, Symbology.EAN_13}) {
            var hits = reader.read(pixels, 160, 48, ReadOptions.quick().symbologies(format));
            assertEquals(1, hits.size());
            assertEquals(format, hits.get(0).symbology());
            assertEquals(format == Symbology.UPC_A ? "036000291452" : "0036000291452", hits.get(0).text());
        }
    }
}
