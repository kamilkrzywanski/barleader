/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import com.google.zxing.aztec.encoder.Encoder;
import io.github.kamilkrzywanski.barleader.BarcodeType;
import io.github.kamilkrzywanski.barleader.BarcodeWriter;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Bits;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class WeakWordsTest {
    @Test
    void qrRecoversLowContrastSpotsFromGrayPixels() {
        var code = BarcodeWriter.encode(BarcodeType.QR_CODE, "TEST-10278");
        int side = (code.width() + 8) * 6;
        GrayU8 image = new GrayU8(side, side);
        Arrays.fill(image.data, (byte) 230);
        Random random = new Random(20278);
        // The first two draws in the replay choose the position of a patch.
        random.nextInt(code.width() - 5);
        random.nextInt(code.width() - 5);
        for (int y = 0; y < code.width(); y++) {
            for (int x = 0; x < code.width(); x++) {
                boolean dark = code.isDark(x, y);
                int value = dark ? 25 : 230;
                if (x >= 9 && y >= 9 && random.nextDouble() < 0.065) {
                    value = dark ? 149 : 106;
                }
                for (int row = 0; row < 6; row++) {
                    int start = ((y + 4) * 6 + row) * side + (x + 4) * 6;
                    Arrays.fill(image.data, start, start + 6, (byte) value);
                }
            }
        }
        var hits = QrFit.read(image, TraceMatrix.of(image), List.of(), false);
        assertEquals("TEST-10278", hits.get(0).text());
    }

    @Test
    void qrCarriesTheWeakBitsThroughTheMaskAndTheMirror() {
        var qr = BarcodeWriter.encode(BarcodeType.QR_CODE, "TEST");
        assertEquals(21, qr.width());
        for (boolean mirror : new boolean[]{false, true}) {
            Bits data = new Bits(21, 21);
            Bits weak = new Bits(21, 21);
            for (int y = 0; y < 21; y++) {
                for (int x = 0; x < 21; x++) {
                    // One bit in each of the first six words. Level M has ten check words.
                    boolean flip = x == 20 && y >= 12 && y % 4 == 0 || x == 18 && y >= 9 && y % 4 == 1;
                    if (flip) {
                        weak.set(mirror ? y : x, mirror ? x : y);
                    }
                    if (qr.isDark(x, y) != flip) {
                        data.set(mirror ? y : x, mirror ? x : y);
                    }
                }
            }
            assertNull(QrDecoder.decodeContent(data));
            assertEquals("TEST", QrDecoder.decodeContent(data, weak).text());
        }
    }

    @Test
    void aztecSkipsLeadingPaddingAndReadsTheOuterLayer() {
        var code = Encoder.encode("AZ", 33, -1);
        int checks = AztecDecoder.checkWords(true, 1, code.getCodeWords());
        int errors = checks / 2 + 1;
        Bits data = new Bits(15, 15);
        Bits weak = new Bits(15, 15);
        // Compact layer one has 104 bits, two padding bits and six-bit words.
        for (int i = 0; i < errors; i++) {
            int pair = 1 + 3 * i;
            weak.set(pair < 13 ? 0 : pair - 13, pair < 13 ? pair : 14);
        }
        for (int y = 0; y < 15; y++) {
            for (int x = 0; x < 15; x++) {
                if (code.getMatrix().get(x, y) != weak.get(x, y)) {
                    data.set(x, y);
                }
            }
        }
        assertNull(AztecDecoder.decodeContent(data, true, 1, code.getCodeWords()));
        assertEquals("AZ", AztecDecoder.decodeContent(data, true, 1, code.getCodeWords(), weak).text());
        weak.flipAll();
        assertNull(AztecDecoder.decodeContent(data, true, 1, code.getCodeWords(), weak));
    }
}
