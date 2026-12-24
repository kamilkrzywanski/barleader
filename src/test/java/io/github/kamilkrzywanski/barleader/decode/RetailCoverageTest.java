/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.BarcodeType;
import io.github.kamilkrzywanski.barleader.BarcodeWriter;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.WriteOptions;
import io.github.kamilkrzywanski.barleader.image.GrayLuminanceSource;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class RetailCoverageTest {
    @Test
    void reportsTheRequestedRepresentationOfUpcA() {
        var image = upc(false);
        var upc = read(image, Symbology.UPC_A);
        assertNotNull(upc);
        assertEquals("036000291452", upc.text());
        var ean = read(image, Symbology.EAN_13);
        assertNotNull(ean);
        assertEquals("0036000291452", ean.text());
        assertNull(read(image, Symbology.EAN_8));
    }

    @Test
    void aClearWrongCheckDigitCannotBeRepairedByPickingAnotherPattern() {
        assertNull(read(upc(true), Symbology.UPC_A));
    }

    private static UpcEanScanner.Found read(GrayU8 image, Symbology type) {
        return RetailCoverage.read(new GrayLuminanceSource(image), image.width, image.height, EnumSet.of(type));
    }

    // Four samples per pixel, five samples per module. The second symbol
    // supplies a different last digit without changing any other bar.
    private static GrayU8 upc(boolean wrongCheck) {
        var options = WriteOptions.defaults().quietZone(0);
        var label = BarcodeWriter.encode(BarcodeType.UPC_A, "036000291452", options);
        var other = BarcodeWriter.encode(BarcodeType.UPC_A, "012345678905", options);
        var image = new GrayU8(144, 40);
        for (int x = 0; x < image.width; x++) {
            int black = 0;
            for (int sample = 0; sample < 4; sample++) {
                int offset = 4 * x + sample - 49;
                if (offset < 0 || offset >= label.width() * 5) {
                    continue;
                }
                int module = offset / 5;
                var code = wrongCheck && module >= label.width() - 10 ? other : label;
                if (code.isDark(module, 0)) {
                    black++;
                }
            }
            for (int y = 0; y < image.height; y++) {
                image.set(x, y, 255 - black * 255 / 4);
            }
        }
        return image;
    }
}
