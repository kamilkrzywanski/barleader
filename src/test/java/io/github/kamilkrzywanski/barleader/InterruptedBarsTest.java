/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.Geometry;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

class InterruptedBarsTest {
    @Test
    void twoDiagonalScratchesCanChangeDigitsWithoutChangingTheChecksum() {
        var random = new Random(271327L * 914705);
        var label = BarcodeWriter.encode(BarcodeType.EAN_13,
                Long.toString(100_000_000_000L + random.nextLong(900_000_000_000L)), WriteOptions.defaults().quietZone(0));
        double pitch = 1.6 + random.nextDouble() * 2.2;
        double slope = 0.55 + random.nextDouble() * 1.25;
        double start = random.nextDouble() * 95;
        double width = 3 + random.nextDouble() * 6;
        GrayU8 image = new GrayU8((int) Math.ceil(95 * pitch) + 64, 144);
        for (int y = 0; y < image.height; y++) {
            for (int x = 0; x < image.width; x++) {
                int ink = 0;
                for (int i = -2; i <= 2; i++) {
                    double u = (x - 32 + 0.17 * i) / pitch;
                    double d = Math.abs(Math.IEEEremainder((u - start) * pitch - slope * (y - 72), 47 * pitch));
                    if (y >= 20 && y < 124 && u >= 0 && u < 95 && label.isDark((int) u, 0) && d > width * pitch / 2) {
                        ink++;
                    }
                }
                image.set(x, y, 220 - 37 * ink + random.nextInt(19) - 9);
            }
        }
        var turned = Geometry.rotateOrthogonal(image, 90).image();
        var options = ReadOptions.aggressive().timeBudgetMillis(Long.MAX_VALUE);
        for (var reader : new BarcodeReader[]{BarcodeReader.sequential(), BarcodeReader.parallel()}) {
            var hits = reader.read(turned.data, turned.width, turned.height, options);
            assertEquals(1, hits.size());
            assertEquals("7023483549531", hits.get(0).text());
            assertEquals("ean-median", hits.get(0).attempt());
        }
        var reader = BarcodeReader.sequential();
        assertEquals(0, reader.read(turned.data, turned.width, turned.height,
                options.symbologies(Symbology.UPC_A)).size());
        assertEquals(0, reader.read(turned.data, turned.width, turned.height,
                options.eanAddOn(EanAddOn.REQUIRE)).size());
    }
}
