/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.retail;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StackedRowsTest {
    private static GrayU8 scratched() {
        GrayU8 image = Bars.image(Bars.modules(Bars.TEXT), 3, 100, 30);
        for (int y = 30; y < 130; y++) {
            int from = y * image.width + 50 + y - 30;
            Arrays.fill(image.data, from, from + 21, (byte) 200);
            Arrays.fill(image.data, from + 140, from + 161, (byte) 200);
        }
        return image;
    }

    @Test
    void findAllContinuesToTheUpperLabelAfterReadingTheMiddleOne() {
        GrayU8 sheet = new GrayU8(345, 380);
        Arrays.fill(sheet.data, (byte) 200);
        GrayU8 middle = scratched();
        System.arraycopy(middle.data, 30 * middle.width, sheet.data, 140 * sheet.width, 100 * middle.width);
        String other = "3815578465628";
        GrayU8 upper = Bars.image(Bars.modules(other), 3, 100, 30);
        for (int y = 0; y < 100; y++) {
            int from = (y + 30) * upper.width + 50 + y;
            Arrays.fill(upper.data, from, from + 16, (byte) 200);
            Arrays.fill(upper.data, from + 140, from + 156, (byte) 200);
        }
        System.arraycopy(upper.data, 30 * upper.width, sheet.data, 15 * sheet.width, 100 * upper.width);
        var options = ReadOptions.aggressive().findAll(true).timeBudgetMillis(Long.MAX_VALUE);
        var hits = BarcodeReader.sequential().read(sheet.data, sheet.width, sheet.height, options);
        assertEquals(List.of(Bars.TEXT, other), hits.stream().map(BarcodeHit::text).toList());
        assertEquals("ean-median", hits.get(0).attempt());
        assertEquals(hits, BarcodeReader.parallel().read(sheet.data, sheet.width, sheet.height, options));
    }

    @Test
    void reconstructsMissingDigits() {
        GrayU8 image = scratched();
        assertEquals(Bars.TEXT, StackedRows.read(image).text());
        var options = ReadOptions.aggressive().timeBudgetMillis(Long.MAX_VALUE);
        var hits = BarcodeReader.sequential().read(image.data, image.width, image.height, options);
        assertEquals(Bars.TEXT, hits.get(0).text());
        assertEquals("ean-median", hits.get(0).attempt());
        assertEquals(hits, BarcodeReader.parallel().read(image.data, image.width, image.height, options));
    }

    @Test
    void threeDifferentLabelsMustNotVoteForAFourth() {
        // Each differs from 5901234123457 at two disjoint digit positions.
        // Taking a median in each column reconstructs that absent number.
        GrayU8 image = Bars.image(Bars.modules("5902224123457"), 3, 100, 30);
        GrayU8 top = Bars.image(Bars.modules("5911134123457"), 3, 100, 30);
        GrayU8 bottom = Bars.image(Bars.modules("5901235113457"), 3, 100, 30);
        System.arraycopy(top.data, 0, image.data, 0, 70 * image.width);
        int start = 96 * image.width;
        System.arraycopy(bottom.data, start, image.data, start, image.data.length - start);
        assertNull(StackedRows.read(image));
    }

    @Test
    void rejectsPersistentDamage() {
        GrayU8 image = scratched();
        for (int y = 0; y < image.height; y++) {
            Arrays.fill(image.data, y * image.width + 140, y * image.width + 190, (byte) 200);
        }
        assertNull(StackedRows.read(image));
    }
}
