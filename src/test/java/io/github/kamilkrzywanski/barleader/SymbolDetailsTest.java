/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.SymbolDetails.Sequence;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The details of the zxing-cpp samples, as their {@code .result.txt} files give them, and of symbols written here. */
class SymbolDetailsTest {
    @Test
    void identifiesTheSamples() throws IOException {
        String[][] samples = {
                {"official/aztec-1/gs1-figure-4.15.1-2-31x31", "]z1"}, {"official/aztec-1/rune-1", "]zC"},
                {"official/datamatrix-4/gs1-figure-4.15.1-2-44x20", "]d8"}, {"official/datamatrix-4/abcd-36x20", "]d7"},
                {"official/qrcode-2/gs1-figure-4.15.1-2", "]Q3"}, {"official-rows/codabar-1/01", "]F0"},
                {"official-rows/telepen-1/telepen-numeric-1", "]B1"},
        };
        for (String[] sample : samples) {
            assertEquals(sample[1], read(sample[0]).identifier(), sample[0]);
        }
        assertTrue(read("official/qrcode-2/gs1-figure-4.15.1-2").gs1());
        assertTrue(read("official/datamatrix-4/gs1-figure-4.15.1-2-44x20").gs1());
        assertFalse(read("official/datamatrix-4/abcd-36x20").gs1());
    }

    @Test
    void tellsThePlaceInASplitMessage() throws IOException {
        for (int i = 0; i < 4; i++) {
            SymbolDetails details = read("official/qrcode-7/01-0" + (i + 1));
            assertEquals(new Sequence(i, 4, "95"), details.sequence());
        }
        SymbolDetails aztec = read("official/aztec-1/Z1-sequence4of7");
        assertEquals(new Sequence(3, 7, "Z1.txt"), aztec.sequence());
        assertEquals("]z6", aztec.identifier());
        assertEquals(new Sequence(1, 3, ""), read("official-rows/maxicode-1/mode5-sequence2of3").sequence());
    }

    @Test
    void tellsASymbolForTheReader() throws IOException {
        assertTrue(read("official/aztec-1/readerinit-full-19x19").readerInitialisation());
        assertFalse(read("official/aztec-1/rune-1").readerInitialisation());
    }

    @Test
    void tellsAGs1CodeFromAPlainOne() {
        SymbolDetails gs1 = write(BarcodeType.GS1_128, "(01)09501101530003(10)AB-123", WriteOptions.defaults());
        assertEquals("]C1", gs1.identifier());
        assertTrue(gs1.gs1());
        SymbolDetails plain = write(BarcodeType.CODE_128, "AB-123", WriteOptions.defaults());
        assertEquals("]C0", plain.identifier());
        assertFalse(plain.gs1());
        assertEquals("]d2", write(BarcodeType.GS1_DATA_MATRIX, "(01)09501101530003(10)AB-123", WriteOptions.defaults()).identifier());
    }

    @Test
    void listsTheEcis() {
        for (BarcodeType type : new BarcodeType[]{BarcodeType.QR_CODE, BarcodeType.DATA_MATRIX, BarcodeType.PDF_417, BarcodeType.AZTEC}) {
            assertEquals(List.of(26), write(type, "Zażółć gęślą jaźń", WriteOptions.defaults()).ecis(), type.name());
            SymbolDetails plain = write(type, "plain text", WriteOptions.defaults());
            assertEquals(List.of(), plain.ecis(), type.name());
            assertNull(plain.sequence(), type.name());
        }
    }

    /** The constructors from before the details give those of the symbology. */
    @Test
    void aHitMadeWithoutDetailsHasItsIdentifier() {
        BarcodeHit hit = new BarcodeHit("4006381333931", Symbology.EAN_13, List.of(), -1, 0.9, "test");
        assertEquals(SymbolDetails.of("]E0"), hit.details());
        BarcodeHit addOn = new BarcodeHit("4006381333931", Symbology.EAN_13, List.of(), -1, 0.9, "test", null, "12");
        assertEquals("]E3", addOn.details().identifier());
        assertEquals("]I1", new BarcodeHit("14006381333938", Symbology.ITF, List.of(), -1, 0.9, "test").details().identifier());
        assertEquals("]I0", new BarcodeHit("123456", Symbology.ITF, List.of(), -1, 0.9, "test").details().identifier());
        assertEquals("]A4", new BarcodeHit("abc", Symbology.CODE_39, List.of(), -1, 0.9, "test").details().identifier());
    }

    private static SymbolDetails read(String sample) throws IOException {
        try (InputStream in = SymbolDetailsTest.class.getResourceAsStream("/" + sample + ".png")) {
            return read(ImageIO.read(in), sample);
        }
    }

    private static SymbolDetails write(BarcodeType type, String content, WriteOptions options) {
        return read(BarcodeWriter.encode(type, content, options).toImage(4), type + " " + content);
    }

    private static SymbolDetails read(BufferedImage image, String what) {
        List<BarcodeHit> hits = BarcodeReader.sequential().read(image,
                ReadOptions.fast().symbologies(EnumSet.allOf(Symbology.class)).timeBudgetMillis(Long.MAX_VALUE));
        assertFalse(hits.isEmpty(), what + " is not read");
        return hits.get(0).details();
    }
}
