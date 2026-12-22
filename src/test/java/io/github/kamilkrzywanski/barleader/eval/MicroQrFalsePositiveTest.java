/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.eval;

import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.BarcodeType;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.Symbology;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class MicroQrFalsePositiveTest {
    @Test
    void invertedAztecCentreIsNotAMicroQr() {
        // Inverted luminance used to give M1 "0826" on this single damaged Aztec.
        var symbol = new DegradedSymbol(BarcodeType.AZTEC, 1582);
        var image = symbol.image();
        for (ReadOptions mode : List.of(ReadOptions.fast(), ReadOptions.aggressive().findAll(true))) {
            var hits = BarcodeReader.sequential().read(image, mode.timeBudgetMillis(Long.MAX_VALUE));
            assertTrue(hits.stream().allMatch(hit -> hit.symbology() == Symbology.AZTEC && symbol.text().equals(hit.text())),
                    hits.toString());
        }
    }
}
