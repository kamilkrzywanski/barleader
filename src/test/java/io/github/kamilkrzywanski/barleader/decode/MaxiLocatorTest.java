/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MaxiLocatorTest {
    private static final String TEXT = "Wikipedia, the free encyclopedia";
    private static final ReadOptions MAXI = ReadOptions.aggressive().symbologies(Symbology.MAXICODE)
            .timeBudgetMillis(Long.MAX_VALUE);

    @Test
    void returnsTheRotatedLabelInsteadOfThePage() {
        var image = sheet(540, 440);
        draw(image, MaxiCodeDecoderTest.wikipedia(), 248, 202, 8, 37, 0.00032, 0.88);
        for (var reader : new BarcodeReader[]{BarcodeReader.sequential(), BarcodeReader.parallel()}) {
            var hits = reader.read(image.data, image.width, image.height, MAXI);
            assertEquals(1, hits.size());
            var hit = hits.get(0);
            assertEquals(TEXT, hit.text());
            assertEquals(Symbology.MAXICODE, hit.symbology());
            assertEquals("maxicode-grid", hit.attempt());
            assertEquals(37, hit.orientationDegrees(), 3);
            assertEquals(4, hit.corners().size());
            for (int i = 0; i < 4; i++) {
                double x = (i == 0 || i == 3 ? -14.5 : 15.5) * 8;
                double y = (i < 2 ? -16.5 : 16.5) * 8 * Math.sqrt(0.75);
                double angle = Math.toRadians(37);
                double dx = x * Math.cos(angle) - y * Math.sin(angle);
                double dy = y * Math.cos(angle) + x * Math.sin(angle);
                double scale = 1 / (1 - 0.00032 * dy);
                assertEquals(248 + dx * scale, hit.corners().get(i).x(), 8);
                assertEquals(202 + dy * scale, hit.corners().get(i).y(), 8);
            }
        }
        assertTrue(BarcodeReader.sequential().read(image.data, image.width, image.height,
                MAXI.maxAttempts(1)).isEmpty());
    }

    @Test
    void findsTouchingModulesAndKeepsStructuredAppend() {
        var image = sheet(810, 410);
        draw(image, MaxiCodeDecoderTest.wikipedia(), 195, 190, 8, 19, 0, 1);
        draw(image, MaxiCodeDecoderTest.sequence(), 594, 180, 8, 141, 0, 0.85);
        var hits = BarcodeReader.sequential().read(image.data, image.width, image.height, MAXI.findAll(true));
        assertEquals(2, hits.size());
        assertTrue(hits.stream().anyMatch(hit -> hit.text().equals(TEXT)));
        var sequence = hits.stream().filter(hit -> hit.details().sequence() != null).findFirst().orElseThrow();
        assertEquals(1, sequence.details().sequence().index());
        assertEquals(3, sequence.details().sequence().size());
    }

    @Test
    void smallLabelOnOtherwiseWhitePaper() {
        var image = sheet(1400, 1100);
        draw(image, MaxiCodeDecoderTest.wikipedia(), 740, 410, 5, 68, 0, 0.88);
        var hits = BarcodeReader.sequential().read(image.data, image.width, image.height, MAXI);
        assertEquals(1, hits.size());
        assertEquals(TEXT, hits.get(0).text());
        assertEquals("maxicode-grid", hits.get(0).attempt());
    }

    @Test
    void lightSymbolsOnDarkBackgrounds() {
        var image = sheet(420, 400);
        draw(image, MaxiCodeDecoderTest.wikipedia(), 188, 208, 7, 203, 0, 0.88);
        for (int i = 0; i < image.data.length; i++) {
            image.data[i] = (byte) ~image.data[i];
        }
        var hits = BarcodeReader.sequential().read(image.data, image.width, image.height, MAXI);
        assertEquals(1, hits.size());
        assertEquals(TEXT, hits.get(0).text());
        assertEquals("maxicode-grid", hits.get(0).attempt());
    }

    @Test
    void ringsAloneCannotProduceAResultAndCancellationStopsTheSearch() {
        var image = sheet(400, 400);
        draw(image, new boolean[33][30], 200, 200, 9, 0, 0, 1);
        assertTrue(MaxiLocator.detect(image, true, () -> false).isEmpty());
        draw(image, MaxiCodeDecoderTest.wikipedia(), 200, 200, 9, 0, 0, 0.88);
        assertEquals(1, MaxiLocator.detect(image, true, () -> false).size());
        int[] checks = {0};
        assertTrue(MaxiLocator.detect(image, true, () -> ++checks[0] >= 16).isEmpty());
        assertTrue(checks[0] >= 16);
    }

    private static GrayU8 sheet(int width, int height) {
        GrayU8 image = new GrayU8(width, height);
        Arrays.fill(image.data, (byte) 255);
        Arrays.fill(image.data, width, width + 60, (byte) 0);
        return image;
    }

    // Render hexagons around the existing decoder fixtures. The dark
    // streak elsewhere on the sheet defeats whole-frame pure sampling.
    private static void draw(GrayU8 image, boolean[][] modules, int cx, int cy, int pitch,
                             int degrees, double tilt, double ink) {
        double angle = Math.toRadians(degrees);
        double cos = Math.cos(angle), sin = Math.sin(angle);
        int extent = 22 * pitch;
        for (int y = -extent; y <= extent; y++) {
            for (int x = -extent; x <= extent; x++) {
                double scale = pitch * (1 + y * tilt);
                double u = (cos * x + sin * y) / scale;
                double v = (cos * y - sin * x) / scale;
                double radius = Math.hypot(u, v);
                if (radius < 4.65) {
                    if (radius < 4.4 && (int) (radius / (4.4 / 6)) % 2 == 1) {
                        image.set(cx + x, cy + y, 0);
                    }
                    continue;
                }
                int row = (int) Math.round(v / Math.sqrt(0.75)) + 16;
                for (int j = Math.max(0, row - 1); j <= Math.min(32, row + 1); j++) {
                    double col = u + 14 - 0.5 * (j & 1);
                    int i = (int) Math.round(col);
                    double dx = Math.abs(i - col);
                    double dy = Math.abs(v - (j - 16) * Math.sqrt(0.75));
                    if (i >= 0 && i < 30 && modules[j][i] && dx * 2 <= ink && dx + Math.sqrt(3) * dy <= ink) {
                        image.set(cx + x, cy + y, 0);
                    }
                }
            }
        }
    }
}
