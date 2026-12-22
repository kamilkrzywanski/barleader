/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.eval.BesideFrame;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * With findAll a read stops once everything the locators found is read, and a Data Matrix shows them no
 * sign: beside an EAN-13 or a Code 128 already read, a blurred or faint one was no longer looked for.
 * The photo sets hold few such symbols with a label, so a change to the stop rule that loses them
 * shows there as nothing. Each {@link BesideFrame} holds a sharp linear symbol and a degraded matrix symbol.
 *
 * <p>The least a mode has to read is pinned a little below what it reads, as a symbol at the edge of
 * reading may go either way with any change; the linear symbol has to read on every frame.
 */
class FindAllBesideTest {
    @Test
    void fastModeReadsADataMatrixBesideALinearSymbol() {
        assertReads(BarcodeType.DATA_MATRIX, ReadOptions.fast(), 120, 90);
    }

    @Test
    void aggressiveModeReadsADataMatrixBesideALinearSymbol() {
        assertReads(BarcodeType.DATA_MATRIX, ReadOptions.aggressive(), 60, 39);
    }

    @Test
    void fastModeReadsAQrCodeBesideALinearSymbol() {
        assertReads(BarcodeType.QR_CODE, ReadOptions.fast(), 60, 34);
    }

    @Test
    void fastModeReadsAnAztecCodeBesideALinearSymbol() {
        assertReads(BarcodeType.AZTEC, ReadOptions.fast(), 60, 29);
    }

    private static void assertReads(BarcodeType type, ReadOptions mode, int frames, int least) {
        int read = read(type, mode, frames);
        assertTrue(read >= least, read + " of " + frames + " " + type + " read in " + mode.mode() + " mode, at least " + least + " expected");
    }

    /** On how many of the first {@code frames} frames of {@code type} findAll reads the matrix symbol. */
    private static int read(BarcodeType type, ReadOptions mode, int frames) {
        ReadOptions all = mode.findAll(true).timeBudgetMillis(Long.MAX_VALUE);
        return (int) BesideFrame.of(type, frames).parallelStream().filter(frame -> {
            List<BarcodeHit> hits = BarcodeReader.sequential().read(frame.luminance(), BesideFrame.WIDTH, BesideFrame.HEIGHT, all);
            assertTrue(hits.stream().anyMatch(hit -> hit.text().equals(frame.linearText())), "the linear symbol of " + frame + ": " + hits);
            if (type == BarcodeType.DATA_MATRIX) {
                assertTrue(hits.size() <= 2 && hits.stream().allMatch(hit -> hit.text().equals(frame.linearText())
                        || hit.symbology() == Symbology.DATA_MATRIX && hit.text().equals(frame.text())), frame + ": " + hits);
            }
            return hits.stream().anyMatch(hit -> hit.text().equals(frame.text()));
        }).count();
    }
}
