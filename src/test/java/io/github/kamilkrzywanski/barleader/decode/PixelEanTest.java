/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.oned.EAN13Writer;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.EanAddOn;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PixelEanTest {
    private static BitMatrix bars(String text) {
        return new EAN13Writer().encode(text, BarcodeFormat.EAN_13, 1, 1, Map.of(EncodeHintType.MARGIN, 40));
    }

    private static GrayU8 sample(BitMatrix bars) {
        var strip = BlurredBars.render(bars, 0.72, 0.375);
        var image = new GrayU8(strip.width, 40);
        for (int y = 0; y < image.height; y++) {
            System.arraycopy(strip.data, 0, image.data, y * image.stride, image.width);
        }
        return image;
    }

    @Test
    void rejectsAClearlyPrintedWrongCheckDigit() {
        var bits = bars("4006381333931");
        assertEquals("4006381333931", PixelEan.read(sample(bits)).text());
        var other = bars("0012345678905");
        // Swap only the last seven-module digit, leaving all the guards intact.
        for (int x = 20 + 85; x < 20 + 92; x++) {
            if (bits.get(x, 0) != other.get(x, 0)) {
                bits.flip(x, 0);
            }
        }
        assertNull(PixelEan.read(sample(bits)));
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
}
