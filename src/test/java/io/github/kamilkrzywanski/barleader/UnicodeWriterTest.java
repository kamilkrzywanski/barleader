package io.github.kamilkrzywanski.barleader;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UnicodeWriterTest {
    private static final List<BarcodeType> TYPES = List.of(BarcodeType.QR_CODE, BarcodeType.DATA_MATRIX, BarcodeType.PDF_417);

    @Test
    void supplementaryCharactersSurviveByteAndTextModeChanges() throws Exception {
        BarcodeReader reader = BarcodeReader.sequential();
        for (BarcodeType type : TYPES) {
            for (boolean compact : List.of(false, true)) {
                WriteOptions options = WriteOptions.defaults().compact(compact);
                // U+03E8 was mistaken for the internal FNC1 marker. A byte run before
                // a long number used to duplicate part of that number in compact PDF417.
                for (String text : List.of("A😀B", "A\u03E8B", "😀😀", "Zażółć 😀𐐷",
                        "ABCDEż12345678901234567", "ABCDE😀12345678901234567")) {
                    Barcode code = BarcodeWriter.encode(type, text, options);
                    BufferedImage image = code.toImage(5);
                    String context = type + " compact=" + compact;
                    assertEquals(List.of(text), reader.read(image).stream().map(BarcodeHit::text).toList(), context);
                    BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(image)));
                    assertEquals(text, new MultiFormatReader().decode(bitmap).getText(), context);
                }
            }
        }
    }

    @Test
    void pdf417KeepsAsciiAndNumbersInTheSelectedUtf16Encoding() throws Exception {
        String text = "ABCDE😀12345678901234567";
        for (boolean compact : List.of(false, true)) {
            WriteOptions options = WriteOptions.defaults().charset(StandardCharsets.UTF_16BE).compact(compact);
            BufferedImage image = BarcodeWriter.encode(BarcodeType.PDF_417, text, options).toImage(5);
            assertEquals(List.of(text), BarcodeReader.sequential().read(image).stream().map(BarcodeHit::text).toList());
            BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(new BufferedImageLuminanceSource(image)));
            assertEquals(text, new MultiFormatReader().decode(bitmap).getText());
        }
    }

    @Test
    void unpairedSurrogatesAreInvalidInput() {
        for (BarcodeType type : TYPES) {
            for (boolean compact : List.of(false, true)) {
                WriteOptions options = WriteOptions.defaults().compact(compact);
                for (String text : List.of("\uD800", "A\uDC00B")) {
                    assertThrows(IllegalArgumentException.class, () -> BarcodeWriter.encode(type, text, options),
                            type + " compact=" + compact);
                }
            }
        }
    }
}
