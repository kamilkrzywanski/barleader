/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class EanCorrelatorTest {
    private static final String TEXT = "4006381333931";

    @Test
    void looseFitChecksTheLeadingMargin() {
        GrayU8 clean = strip();
        assertEquals(TEXT, EanCorrelator.readLoose(clean).text());
        for (int y = 0; y < clean.height; y++) {
            for (int x = 0; x < 36; x++) {
                clean.set(x, y, 0);
            }
        }
        assertNull(EanCorrelator.readLoose(clean));
    }

    @Test
    void looseFitRejectsDigitsWhoseCentresDisagree() {
        GrayU8 strip = strip();
        // Keep four of five pixels of each module. Their average still reads the
        // original number with a valid checksum, but the centres contradict it.
        for (int y = 0; y < strip.height; y++) {
            for (int i = 3; i < 17; i++) {
                int x = 45 + 5 * i + 2;
                strip.set(x, y, 255 - strip.get(x, y));
            }
        }
        assertNull(EanCorrelator.readLoose(strip));
    }

    private static GrayU8 strip() {
        Barcode code = BarcodeWriter.encode(BarcodeType.EAN_13, TEXT, WriteOptions.defaults().quietZone(0));
        GrayU8 image = new GrayU8(565, 24);
        for (int y = 0; y < image.height; y++) {
            for (int x = 0; x < image.width; x++) {
                image.set(x, y, x >= 45 && x < 520 && code.isDark((x - 45) / 5, 0) ? 25 : 230);
            }
        }
        return image;
    }
}
