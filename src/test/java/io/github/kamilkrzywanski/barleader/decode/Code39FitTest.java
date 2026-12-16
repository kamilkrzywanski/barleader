/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.oned.Code128Writer;
import com.google.zxing.oned.Code39Writer;
import io.github.kamilkrzywanski.barleader.image.BinaryBitmap;
import io.github.kamilkrzywanski.barleader.image.GrayLuminanceSource;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Code39FitTest {
    /** Narrow bars of 1.1 pixels at eight phases against the pixels, which the row scan reads at some or none: the fit reads each, both ways round. */
    @Test
    void readsNarrowBarsOfAPixelAtEveryPhase() {
        BitMatrix bars = bars("9067858", 2);
        int rowScan = 0;
        for (int eighth = 0; eighth < 8; eighth++) {
            GrayU8 strip = BlurredBars.render(bars, 1.1, eighth / 8.0);
            if (Code39Scanner.read(BinaryBitmap.global(new GrayLuminanceSource(strip))) != null) {
                rowScan++;
            }
            Code39Fit.Found found = read(strip);
            assertNotNull(found, "phase " + eighth);
            assertEquals("9067858", found.text());
            assertFalse(found.upsideDown());
            Code39Fit.Found turned = read(mirror(strip));
            assertNotNull(turned, "mirrored phase " + eighth);
            assertEquals("9067858", turned.text());
            assertTrue(turned.upsideDown());
        }
        assertTrue(rowScan < 8, rowScan + " phases read by the row scan");
    }

    @Test
    void readsBothRatiosOfWideToNarrow() {
        for (int wide : new int[]{2, 3}) {
            for (String text : new String[]{"ABC-1234", "X/5 $7.+", "00112233445566"}) {
                Code39Fit.Found found = read(BlurredBars.render(bars(text, wide), 1.3, 0.4));
                assertNotNull(found, text + " with wide bars of " + wide);
                assertEquals(text, found.text());
            }
        }
    }

    @Test
    void readsNothingOnBarsOfAnotherKind() {
        Random random = new Random(39);
        for (int trial = 0; trial < 40; trial++) {
            BitMatrix bars = new BitMatrix(200, 1);
            for (int x = 14, width, bar = 1; x < 186; x += width, bar ^= 1) {
                width = 1 + random.nextInt(3);
                if (bar == 1) {
                    bars.setRegion(x, 0, Math.min(width, 186 - x), 1);
                }
            }
            assertNull(read(BlurredBars.render(bars, 1.1, 0.3)), "trial " + trial);
            BitMatrix other = new Code128Writer().encode("ED48226" + (1000 + trial), BarcodeFormat.CODE_128, 1, 1, Map.of(EncodeHintType.MARGIN, 24));
            assertNull(read(BlurredBars.render(other, 1.1, 0.3)), "Code 128 " + trial);
        }
    }

    private static Code39Fit.Found read(GrayU8 strip) {
        return Code39Fit.read(new StripBands(strip));
    }

    /** {@code text} between asterisks with twelve modules of quiet zone, wide bars and spaces {@code wide} narrow ones. */
    private static BitMatrix bars(String text, int wide) {
        // ZXing writes wide elements of two modules.
        BitMatrix two = new Code39Writer().encode(text, BarcodeFormat.CODE_39, 1, 1, Map.of(EncodeHintType.MARGIN, 24));
        if (wide == 2) {
            return two;
        }
        int modules = 0;
        for (int pass = 0; ; pass++) {
            BitMatrix out = pass == 0 ? null : new BitMatrix(modules, 1);
            int at = 0;
            for (int x = 0, next; x < two.getWidth(); x = next) {
                next = x;
                while (next < two.getWidth() && two.get(next, 0) == two.get(x, 0)) {
                    next++;
                }
                int width = next - x == 2 ? wide : next - x;
                if (out != null && two.get(x, 0)) {
                    out.setRegion(at, 0, width, 1);
                }
                at += width;
            }
            if (out != null) {
                return out;
            }
            modules = at;
        }
    }

    private static GrayU8 mirror(GrayU8 strip) {
        GrayU8 out = new GrayU8(strip.width, strip.height);
        for (int y = 0; y < strip.height; y++) {
            for (int x = 0; x < strip.width; x++) {
                out.set(strip.width - 1 - x, y, strip.get(x, y));
            }
        }
        return out;
    }
}
