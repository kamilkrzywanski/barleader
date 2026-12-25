package io.github.kamilkrzywanski.barleader.decode;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.oned.Code128Writer;
import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.EanAddOn;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.BinaryBitmap;
import io.github.kamilkrzywanski.barleader.image.GrayLuminanceSource;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.image.PixelMap;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Code128ScannerTest {
    /**
     * A parcel label as BarBeR's ParcelBar photographs it: modules of 1.3 pixels, each pixel the
     * average of what it covers, at eight phases of the bars against the pixels. Whole-pixel edges
     * round the widths to other symbols; edges in quarter pixels read every phase.
     */
    @Test
    void readsModulesUnderTwoPixelsFromTheirEdgesInQuarterPixels() {
        String text = "ED482267729TH";
        for (int eighth = 0; eighth < 8; eighth++) {
            BinaryBitmap image = BinaryBitmap.global(new GrayLuminanceSource(BlurredBars.render(
                    new Code128Writer().encode(text, BarcodeFormat.CODE_128, 1, 1), 1.3, eighth / 8.0)));
            assertNull(Code128Decoder.decodeSpan(image.runs(0, false)), "phase " + eighth);
            Code128Scanner.Found found = Code128Scanner.read(image);
            assertNotNull(found, "phase " + eighth);
            assertEquals(text, found.text());
        }
    }

    @Test
    void looksPastAConflictingRowInTheConfirmingStrip() {
        var image = label();
        // Both confirming strips start their search on a conflicting row.
        row(image, 16, "76543210");
        row(image, 32, "76543210");
        row(image, 33, "12345678");
        var hits = readMiddleRow(image);
        assertEquals(1, hits.size());
        assertEquals("12345678", hits.get(0).text());
    }

    @Test
    void aNeighbourWithDifferentTextOrAnExtraFnc1CannotConfirmTheMiddleRow() {
        var image = label();
        for (int y = 12; y < 20; y++) {
            row(image, y, "76543210");
            row(image, y + 16, "\u00f112345678");
        }
        assertTrue(readMiddleRow(image).isEmpty());
    }

    private static GrayU8 label() {
        var image = new GrayU8(300, 48);
        Arrays.fill(image.data, (byte) 255);
        row(image, 24, "12345678");
        return image;
    }

    private static void row(GrayU8 image, int y, String text) {
        var bars = new Code128Writer().encode(text, BarcodeFormat.CODE_128, image.width, 1);
        for (int x = 0; x < image.width; x++) {
            image.set(x, y, bars.get(x, 0) ? 0 : 255);
        }
    }

    private static List<BarcodeHit> readMiddleRow(GrayU8 image) {
        // Only the primary search is restricted. Confirmation samples the original image.
        boolean[] rows = new boolean[image.height];
        rows[24] = true;
        return BitmapDecoder.read(image, PixelMap.IDENTITY, "test", 0, 1,
                Set.of(Symbology.CODE_128), false, false, EanAddOn.IGNORE, rows);
    }
}
