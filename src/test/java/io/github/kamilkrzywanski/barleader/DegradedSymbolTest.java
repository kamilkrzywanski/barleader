/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.eval.DegradedSymbol;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Aztec Codes and Data Matrix symbols out of focus, shaken, bent and badly printed, 400 random ones each
 * ({@link DegradedSymbol}). The tests of the single steps hold chosen cases that have to read; this one shows when a
 * change makes such symbols read less often over all.
 *
 * <p>The least fast mode has to read is pinned a little below what it reads, as a symbol at the edge of reading may go
 * either way with any change. No text may be wrong.
 */
class DegradedSymbolTest {
    @Test
    void fastModeReadsDegradedAztecCodes() {
        assertReads(BarcodeType.AZTEC, 268);
    }

    @Test
    void fastModeReadsDegradedDataMatrixSymbols() {
        assertReads(BarcodeType.DATA_MATRIX, 306);
    }

    @Test
    void aggressiveRecoversABlurredAztecFromLuminance() {
        DegradedSymbol symbol = new DegradedSymbol(BarcodeType.AZTEC, 75);
        DegradedSymbol.Photo photo = symbol.photo();
        ReadOptions options = ReadOptions.aggressive().timeBudgetMillis(Long.MAX_VALUE);
        for (boolean all : List.of(false, true)) {
            ReadOptions mode = options.findAll(all);
            List<BarcodeHit> read = BarcodeReader.sequential().read(photo.luminance(), photo.side(), photo.side(), mode);
            assertEquals(List.of(symbol.text()), read.stream().map(BarcodeHit::text).toList());
            assertEquals(Symbology.AZTEC, read.get(0).symbology());
            assertEquals(read, BarcodeReader.parallel().read(photo.luminance(), photo.side(), photo.side(), mode));
        }
        for (ReadOptions limited : List.of(options.maxAttempts(1), options.symbologies(Symbology.QR_CODE))) {
            assertTrue(BarcodeReader.sequential().read(photo.luminance(), photo.side(), photo.side(), limited).isEmpty());
        }
    }

    private static void assertReads(BarcodeType type, int least) {
        ReadOptions options = ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE);
        List<DegradedSymbol> symbols = DegradedSymbol.of(type, 400);
        List<String> wrong = Collections.synchronizedList(new ArrayList<>());
        long read = symbols.parallelStream().filter(symbol -> {
            DegradedSymbol.Photo photo = symbol.photo();
            List<BarcodeHit> hits = BarcodeReader.sequential().read(photo.luminance(), photo.side(), photo.side(), options);
            for (BarcodeHit hit : hits) {
                if (!hit.text().equals(symbol.text())) {
                    wrong.add(symbol + ": " + hit);
                }
            }
            return !hits.isEmpty();
        }).count() - wrong.size();
        assertEquals(List.of(), wrong);
        assertTrue(read >= least, read + " of " + symbols.size() + " " + type + " read, at least " + least + " expected");
    }
}
