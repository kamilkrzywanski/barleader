/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.GrayImages;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChromaTest {
    @Test
    void colourEdgesCanSurviveEvenWhenTheirLuminanceMatches() {
        checkColour(false);
        checkColour(true);
    }

    private static void checkColour(boolean inverted) {
        var code = BarcodeWriter.encode(BarcodeType.QR_CODE, "C59", WriteOptions.defaults());
        var image = new BufferedImage(5 * code.width(), 5 * code.height(), BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, code.isDark(x / 5, y / 5) != inverted ? 0xDC1414 : 0x147B14);
            }
        }
        var hits = BarcodeReader.sequential().read(image, ReadOptions.aggressive().timeBudgetMillis(Long.MAX_VALUE));
        assertEquals(1, hits.size());
        assertEquals("C59", hits.get(0).text());
        assertTrue(hits.get(0).attempt().startsWith("chroma-"));
        var options = ReadOptions.aggressive().timeBudgetMillis(Long.MAX_VALUE);
        var reader = BarcodeReader.sequential();
        // The existing channel-max fallback has no attempt charge.
        assertTrue(reader.read(image, options.maxAttempts(1)).stream()
                .noneMatch(hit -> hit.attempt().startsWith("chroma-")));
        assertTrue(reader.read(image, options.symbologies(Symbology.DATA_MATRIX)).isEmpty());
        assertNull(Chroma.project(image, GrayImages.from(image), () -> true));
    }

    @Test
    void hiddenColoursDoNotSupplyEvidence() {
        var image = new BufferedImage(100, 100, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 100; y++) {
            for (int x = 0; x < 100; x++) {
                image.setRGB(x, y, x % 4 < 2 ? 0xDC1414 : 0x147B14);
            }
        }
        assertNull(Chroma.project(image, GrayImages.from(image), () -> false));
    }
}
