/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import com.google.zxing.oned.EAN13Writer;
import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InvalidPrintTest {
    @Test
    void changingAnotherDigitCannotRescueABadCheckDigit() {
        // At 1.5 pixels per module the scan rows used to report 0089873448577.
        GrayU8 image = printed("0069873448579", 15, 250);
        ReadOptions options = ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE).findAll(true).symbologies(Symbology.EAN_13);
        assertTrue(BarcodeReader.sequential().read(image.data, image.width, image.height, options).isEmpty());

        GrayU8 intact = printed("0069873448579", 15, 0);
        var hits = BarcodeReader.sequential().read(intact.data, intact.width, intact.height, options);
        assertEquals(List.of("0069873448579"), hits.stream().map(BarcodeHit::text).toList());
    }

    @Test
    void checksUpcInEitherDirectionWithoutReturningTheInvalidDigits() {
        GrayU8 image = printed("0069873448579", 20, 250);
        ImagePoint left = new ImagePoint(16, 30);
        ImagePoint right = new ImagePoint(205, 30);
        for (var points : List.of(List.of(left, right), List.of(right, left))) {
            HitCollector hits = new HitCollector(image);
            assertFalse(hits.add(new BarcodeHit("069873448517", Symbology.UPC_A, points, 0, 0.9, "test")));
            assertTrue(hits.isEmpty());
        }
    }

    @Test
    void ambiguousDamageOnAValidLabelDoesNotSufficeToVetoIt() {
        String text = "4075833670825";
        GrayU8 image = printed(text, 20, 135);
        double[] area = {16, 22, 205, 22, 205, 38, 16, 38};
        // Thresholding favours the wrong check digit, but its fit is too close to the original.
        assertTrue(SourceCheck.contradicted(image, area, text));
        assertFalse(SourceCheck.invalidPrint(image, area, text));
        var points = List.of(new ImagePoint(16, 30), new ImagePoint(205, 30));
        assertTrue(new HitCollector(image).add(new BarcodeHit(text, Symbology.EAN_13, points, 0, 0.9, "test")));
    }

    // Replace the final digit with a 7 at the given ink level (0 to 250).
    private static GrayU8 printed(String text, int tenths, int opacity) {
        EAN13Writer writer = new EAN13Writer();
        boolean[] bars = writer.encode(text);
        boolean[] donor = writer.encode("5901234123457");
        GrayU8 image = new GrayU8(240, 60);
        Arrays.fill(image.data, (byte) 255);
        for (int x = 0; x < 190; x++) {
            int ink = 0;
            for (int i = 0; i < 10; i++) {
                int module = (10 * x + i) / tenths;
                if (module < bars.length) {
                    int change = module >= 85 && module < 92 ? opacity : 0;
                    ink += (bars[module] ? 250 - change : 0) + (donor[module] ? change : 0);
                }
            }
            for (int y = 8; y < 52; y++) {
                image.set(16 + x, y, 255 - ink / 10);
            }
        }
        return image;
    }
}
