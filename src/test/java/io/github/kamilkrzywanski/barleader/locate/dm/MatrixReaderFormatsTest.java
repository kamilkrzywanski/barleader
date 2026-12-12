package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.BinaryBitmap;
import io.github.kamilkrzywanski.barleader.image.BlackMatrix;
import io.github.kamilkrzywanski.barleader.image.GrayLuminanceSource;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.image.PixelMap;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Which formats an attempt reads, as it is and inverted, with findAll. */
class MatrixReaderFormatsTest {
    private static final Set<Symbology> BOTH = EnumSet.of(Symbology.QR_CODE, Symbology.DATA_MATRIX);

    @Test
    void onePolarityVariantsReadOnlyQrInverted() throws Exception {
        BlackMatrix inverted = matrix(true);
        assertEquals(Set.of(Symbology.QR_CODE, Symbology.DATA_MATRIX), read(inverted, "original-hybrid"));
        assertEquals(Set.of(Symbology.QR_CODE, Symbology.DATA_MATRIX), read(inverted, "inverted-luma"));
        assertEquals(Set.of(Symbology.QR_CODE), read(inverted, "pad-4"));
        assertEquals(Set.of(Symbology.QR_CODE), read(inverted, "downscale-2"));
    }

    @Test
    void illuminationAndOtsuDoNotLookForDataMatrix() throws Exception {
        BlackMatrix plain = matrix(false);
        assertEquals(Set.of(Symbology.QR_CODE, Symbology.DATA_MATRIX), read(plain, "contrast-stretch"));
        assertEquals(Set.of(Symbology.QR_CODE), read(plain, "illumination"));
        assertEquals(Set.of(Symbology.QR_CODE), read(plain, "otsu"));
        assertEquals(List.of(), MatrixReader.read(plain, PixelMap.IDENTITY, "otsu", 0, 0.7,
                EnumSet.of(Symbology.DATA_MATRIX), true));
    }

    private static Set<Symbology> read(BlackMatrix black, String attempt) {
        EnumSet<Symbology> formats = EnumSet.noneOf(Symbology.class);
        for (BarcodeHit hit : MatrixReader.read(black, PixelMap.IDENTITY, attempt, 0, 0.7, BOTH, true)) {
            formats.add(hit.symbology());
        }
        // The same with the detectors side by side on the calling thread.
        EnumSet<Symbology> together = EnumSet.noneOf(Symbology.class);
        for (BarcodeHit hit : MatrixReader.read(black, PixelMap.IDENTITY, attempt, 0, 0.7, BOTH, true,
                tasks -> tasks.forEach(Runnable::run))) {
            together.add(hit.symbology());
        }
        assertEquals(formats, together, attempt);
        return formats;
    }

    /** A QR code and a Data Matrix side by side, white on black when {@code inverted}. */
    private static BlackMatrix matrix(boolean inverted) throws Exception {
        com.google.zxing.common.BitMatrix qr = new com.google.zxing.qrcode.QRCodeWriter()
                .encode("QR-FORMATS", com.google.zxing.BarcodeFormat.QR_CODE, 200, 200);
        com.google.zxing.common.BitMatrix dm = new com.google.zxing.datamatrix.DataMatrixWriter()
                .encode("DM-FORMATS", com.google.zxing.BarcodeFormat.DATA_MATRIX, 160, 160);
        GrayU8 gray = new GrayU8(480, 260);
        java.util.Arrays.fill(gray.data, (byte) 255);
        paint(gray, qr, 20, 30);
        paint(gray, dm, 280, 50);
        if (inverted) {
            for (int i = 0; i < gray.data.length; i++) {
                gray.data[i] = (byte) (255 - (gray.data[i] & 0xff));
            }
        }
        return BinaryBitmap.hybrid(new GrayLuminanceSource(gray)).getBlackMatrix();
    }

    private static void paint(GrayU8 gray, com.google.zxing.common.BitMatrix symbol, int left, int top) {
        for (int y = 0; y < symbol.getHeight(); y++) {
            for (int x = 0; x < symbol.getWidth(); x++) {
                if (symbol.get(x, y)) {
                    gray.data[(top + y) * gray.width + left + x] = 0;
                }
            }
        }
    }
}
