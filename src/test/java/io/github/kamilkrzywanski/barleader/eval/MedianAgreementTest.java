/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.eval;

import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MedianAgreementTest {
    @Test
    void blurredSegmentsNeedAnIndependentMatchToTheFullProfile() {
        var reader = BarcodeReader.sequential();
        var options = ReadOptions.aggressive().timeBudgetMillis(Long.MAX_VALUE);
        var ean = LabelReplay.frame(1311108, 70);
        var hits = reader.read(ean.pixels(), LabelReplay.SIDE, LabelReplay.SIDE, options);
        assertEquals(1, hits.size());
        assertEquals("9532474280929", hits.get(0).text());
        var itf = LabelReplay.frame(1304972, 38);
        assertEquals(0, reader.read(itf.pixels(), LabelReplay.SIDE, LabelReplay.SIDE, options).size());
    }

    @Test
    void damagedRowsCannotRewriteTheTwoMatchingMedians() {
        var reader = BarcodeReader.sequential();
        var options = ReadOptions.aggressive().timeBudgetMillis(Long.MAX_VALUE);
        int[][] cases = {{937837, 38}, {1031923, 66}, {1038780, 2}, {1038931, 38}, {1047090, 38}};
        for (int[] input : cases) {
            var frame = LabelReplay.frame(input[0], input[1]);
            var hits = reader.read(frame.pixels(), LabelReplay.SIDE, LabelReplay.SIDE, options);
            assertEquals(1, hits.size());
            assertEquals(frame.label().text(), hits.get(0).text());
        }
    }
}
