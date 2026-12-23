/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.eval;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.BarcodeType;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AztecRecoveryTest {
    @Test
    void doesNotReadCheckWordsAsTextWhenTheBullseyeOverstatesTheLength() {
        // The bullseye gives 63 data words, the fitted grid gives 45. Both pass correction.
        DegradedSymbol symbol = new DegradedSymbol(BarcodeType.AZTEC, 9465);
        var image = symbol.image();
        for (ReadOptions options : List.of(ReadOptions.fast(), ReadOptions.aggressive().findAll(true))) {
            var unlimited = options.timeBudgetMillis(Long.MAX_VALUE);
            var hits = BarcodeReader.sequential().read(image, unlimited);
            assertEquals(List.of(symbol.text()), hits.stream().map(BarcodeHit::text).toList());
            assertEquals(hits, BarcodeReader.parallel().read(image, unlimited));
        }
    }

    @Test
    void recoversDifferentBlurWidthsOnGrayImages() {
        ReadOptions options = ReadOptions.aggressive().timeBudgetMillis(Long.MAX_VALUE);
        // 68 needs the narrow filter, 180 the wide one and 391 the intermediate one. The gray image converts
        // differently from the same pixels supplied directly as luminance.
        for (int seed : List.of(68, 180, 391)) {
            DegradedSymbol symbol = new DegradedSymbol(BarcodeType.AZTEC, seed);
            var image = symbol.image();
            var hits = BarcodeReader.sequential().read(image, options);
            assertEquals(List.of(symbol.text()), hits.stream().map(BarcodeHit::text).toList());
            assertEquals(hits, BarcodeReader.parallel().read(image, options));
        }
    }
}
