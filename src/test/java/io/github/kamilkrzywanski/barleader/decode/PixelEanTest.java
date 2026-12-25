/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.oned.EAN8Writer;
import com.google.zxing.oned.EAN13Writer;
import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.EanAddOn;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PixelEanTest {
    private static BitMatrix bars(String text) {
        return new EAN13Writer().encode(text, BarcodeFormat.EAN_13, 1, 1, Map.of(EncodeHintType.MARGIN, 40));
    }

    private static GrayU8 sample(BitMatrix bars) {
        return sample(bars, 0.72, 0.375);
    }

    private static GrayU8 sample(BitMatrix bars, double pitch, double phase) {
        var strip = BlurredBars.render(bars, pitch, phase);
        var image = new GrayU8(strip.width, 40);
        for (int y = 0; y < image.height; y++) {
            System.arraycopy(strip.data, 0, image.data, y * image.stride, image.width);
        }
        return image;
    }

    private static BitMatrix eight(String digits) {
        return new EAN8Writer().encode(digits, BarcodeFormat.EAN_8, 1, 1, Map.of(EncodeHintType.MARGIN, 40));
    }

    private static BarcodeHit eightCandidate(int y) {
        return new BarcodeHit("28035411", Symbology.EAN_8, List.of(new ImagePoint(21, y), new ImagePoint(93, y)),
                0, .9, "original-hybrid");
    }

    @Test
    void checksEightDigitsAgainstThreeRowsWithoutUsingTheChecksumToChooseThem() {
        var bits = eight("98035410");
        var hits = new HitCollector(sample(bits, 1.07, .25));
        assertTrue(hits.add(eightCandidate(20)));
        assertEquals("98035410", hits.list().get(0).text());
        assertEquals(Symbology.EAN_8, hits.list().get(0).symbology());

        // Replace only the printed check digit with 1.
        var other = eight("28035411");
        for (int x = 20 + 57; x < 20 + 64; x++) {
            if (bits.get(x, 0) != other.get(x, 0)) {
                bits.flip(x, 0);
            }
        }
        assertFalse(new HitCollector(sample(bits, 1.07, .25)).add(eightCandidate(20)));
    }

    @Test
    void aNeighbouringEightDigitLabelCannotOverrideTheReportedRow() {
        var image = sample(eight("98035410"), 1.07, .25);
        var lower = sample(eight("28035411"), 1.07, .25);
        System.arraycopy(lower.data, 0, image.data, 20 * image.stride, 20 * image.stride);
        var hits = new HitCollector(image);
        assertTrue(hits.add(eightCandidate(20)));
        assertEquals("28035411", hits.list().get(0).text());
        assertNull(PixelEan.alternativeEight(image, eightCandidate(19), null));
    }

    @Test
    void rejectsAClearlyPrintedWrongCheckDigit() {
        var bits = bars("4006381333931");
        assertEquals("4006381333931", PixelEan.read(sample(bits)).text());
        replaceCheckDigit(bits, bars("0012345678905"));
        assertNull(PixelEan.read(sample(bits)));
    }

    private static void replaceCheckDigit(BitMatrix bits, BitMatrix other) {
        // Swap only the last seven-module digit, leaving all the guards intact.
        for (int x = 20 + 85; x < 20 + 92; x++) {
            if (bits.get(x, 0) != other.get(x, 0)) {
                bits.flip(x, 0);
            }
        }
    }

    @Test
    void aWrongCheckDigitCannotChangeAnEarlierDigitInTheRowScan() {
        var bits = bars("0012345678905");
        replaceCheckDigit(bits, bars("4006381333931"));
        var image = sample(bits, 0.98, 0.125);
        // The row scan used to report UPC-A 012345618901 instead of rejecting the print.
        var fast = ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE);
        var reader = BarcodeReader.sequential();
        assertTrue(reader.read(image.data, image.width, image.height, fast).isEmpty());
    }

    @Test
    void aGoodLabelBelowABadPrintCanHaveTheSameEndpoints() {
        var good = bars("0012345678905");
        var bad = bars("0012345678905");
        replaceCheckDigit(bad, bars("4006381333931"));
        var image = sample(bad, 0.98, 0.125);
        var lower = sample(good, 0.98, 0.125);
        System.arraycopy(lower.data, 0, image.data, 27 * image.stride, 13 * image.stride);

        var hits = new HitCollector(image);
        assertFalse(hits.add(candidate("012345618901", 12)));
        assertTrue(hits.add(candidate("012345678905", 33)));
    }

    private static BarcodeHit candidate(String text, int y) {
        return new BarcodeHit(text, Symbology.UPC_A, List.of(new ImagePoint(20, y), new ImagePoint(112, y)),
                0, 0.9, "scan-rows");
    }

    @Test
    void oneBandAloneIsNotEnough() {
        var image = sample(bars("4006381333931"));
        Arrays.fill(image.data, 0, 16 * image.stride, (byte) 200);
        Arrays.fill(image.data, 25 * image.stride, image.data.length, (byte) 200);
        assertNull(PixelEan.read(image));
    }

    @Test
    void scanRespectsRequestedFormatsAndSupplement() {
        var image = sample(bars("0012345678905"));
        var fast = ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE);
        var reader = BarcodeReader.sequential();
        var hits = reader.read(image.data, image.width, image.height, fast.findAll(true));
        assertEquals(1, hits.size());
        assertEquals("ean-pixels", hits.get(0).attempt());
        assertEquals(Symbology.UPC_A, hits.get(0).symbology());
        assertEquals("012345678905", hits.get(0).text());
        var ean = reader.read(image.data, image.width, image.height, fast.symbologies(Symbology.EAN_13));
        assertEquals("0012345678905", ean.get(0).text());
        for (var options : new ReadOptions[]{fast.eanAddOn(EanAddOn.REQUIRE), fast.symbologies(Symbology.CODE_128),
                fast.maxAttempts(1), ReadOptions.quick()}) {
            assertTrue(reader.read(image.data, image.width, image.height, options).isEmpty());
        }
    }

    @Test
    void recoversBlurredBarsWithoutRepairingAnInvalidPrint() {
        var bits = bars("4006381333931");
        var image = blurred(sample(bits));
        var hits = BarcodeReader.sequential().read(image.data, image.width, image.height,
                ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE));
        assertEquals(1, hits.size());
        assertEquals("4006381333931", hits.get(0).text());
        assertEquals("ean-pixels", hits.get(0).attempt());

        replaceCheckDigit(bits, bars("0012345678905"));
        assertNull(PixelEan.read(blurred(sample(bits))));
    }

    private static GrayU8 blurred(GrayU8 image) {
        // Use a different kernel from the one assumed by the inverse.
        var blurred = new GrayU8(image.width, image.height);
        for (int y = 0; y < image.height; y++) {
            for (int x = 0; x < image.width; x++) {
                int left = image.get(Math.max(0, x - 1), y);
                int right = image.get(Math.min(image.width - 1, x + 1), y);
                blurred.set(x, y, (int) Math.round(.68 * image.get(x, y) + .16 * (left + right)));
            }
        }
        return blurred;
    }
}
