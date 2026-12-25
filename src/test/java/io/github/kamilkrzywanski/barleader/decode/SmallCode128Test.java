/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.oned.Code128Writer;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SmallCode128Test {
    private static BitMatrix encode(String payload) {
        return new Code128Writer().encode(payload, BarcodeFormat.CODE_128, 1, 1, Map.of(EncodeHintType.MARGIN, 32));
    }

    private static GrayU8 render(BitMatrix bars, int phase) {
        var strip = BlurredBars.render(bars, .87, phase / 8.0);
        var image = new GrayU8(strip.width, 40);
        for (int y = 0; y < image.height; y++) {
            System.arraycopy(strip.data, 0, image.data, y * image.width, image.width);
        }
        return image;
    }

    @Test
    void canUseTheOriginalPixelsForAnIsolatedGs1Code() {
        var fast = ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE);
        var reader = BarcodeReader.sequential();
        int recovered = 0;
        for (int i = 0; i < 8; i++) {
            var image = render(encode("\u00f10109506000134352"), i);
            var hits = reader.read(image.data, image.width, image.height, fast);
            for (var hit : hits) {
                assertEquals(Symbology.CODE_128, hit.symbology());
                assertEquals("0109506000134352", hit.text());
                assertEquals("]C1", hit.details().identifier());
                if (hit.attempt().equals("code128-original")) {
                    recovered++;
                }
            }
        }
        assertTrue(recovered > 0);
    }

    @Test
    void rejectsMisprintedChecksEvenWhenAllRowsAreIdentical() {
        var bars = encode("12345678");
        var other = encode("12345679");
        // Quiet zone, then stop. Change only the preceding 11 modules.
        int end = bars.getWidth() - 16 - 13;
        for (int x = end - 11; x < end; x++) {
            if (bars.get(x, 0) != other.get(x, 0)) {
                bars.flip(x, 0);
            }
        }
        for (int phase = 0; phase < 8; phase++) {
            var image = render(bars, phase);
            assertNull(Code128Fit.confirmed(new StripBands(image), () -> false));
        }
    }

    @Test
    void cannotConfirmASingleBandOrIgnoreCancellation() {
        var image = render(encode("12345678"), 3);
        assertNull(Code128Fit.confirmed(new StripBands(image), () -> true));
        Arrays.fill(image.data, 0, 16 * image.stride, (byte) 200);
        Arrays.fill(image.data, 25 * image.stride, image.data.length, (byte) 200);
        assertNull(Code128Fit.confirmed(new StripBands(image), () -> false));
    }
}
