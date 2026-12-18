/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.eval.DataMatrixSheet;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Scanned A4 pages with several Data Matrix symbols ({@link DataMatrixSheet}), read with findAll for Data Matrix alone,
 * as issue 71 read them. A Data Matrix shows the locators no sign, so once one was read a read with findAll ended
 * where everything the locators found was read, and left out the mean threshold that reads a faint symbol: 0.4.0
 * returned fewer symbols of such pages than 0.3.0 had.
 *
 * <p>On each page here one symbol is read only because a Data Matrix was read before: on the sheets of labels without
 * print the variants then still read the page, on the others the mean threshold reads a faint one. Every symbol of
 * these pages has to be read, in fast and in aggressive mode, and no text may be wrong.
 */
class DataMatrixSheetTest {
    /** Sheets of labels on which the variants read a symbol once everything the locators found is read. */
    private static final List<Integer> LABELS = List.of(92, 125);
    /** Pages of print with a faint symbol that only the mean threshold reads. */
    private static final List<Integer> FAINT = List.of(59, 74, 134, 150, 157);

    @Test
    void fastModeReadsEverySymbolOfThePages() {
        assertReadsAll(ReadOptions.fast());
    }

    @Test
    void aggressiveModeReadsEverySymbolOfThePages() {
        assertReadsAll(ReadOptions.aggressive());
    }

    private static void assertReadsAll(ReadOptions mode) {
        ReadOptions options = mode.symbologies(Symbology.DATA_MATRIX).findAll(true).timeBudgetMillis(Long.MAX_VALUE);
        List<Integer> seeds = new ArrayList<>(LABELS);
        seeds.addAll(FAINT);
        List<String> missed = Collections.synchronizedList(new ArrayList<>());
        List<String> wrong = Collections.synchronizedList(new ArrayList<>());
        seeds.parallelStream().forEach(seed -> {
            DataMatrixSheet.Page page = new DataMatrixSheet(seed).page();
            List<String> read = new ArrayList<>();
            for (BarcodeHit hit : BarcodeReader.sequential().read(page.luminance(), page.width(), page.height(), options)) {
                read.add(hit.text());
                if (hit.symbology() != Symbology.DATA_MATRIX || !page.texts().contains(hit.text())) {
                    wrong.add("page " + seed + ": " + hit);
                }
            }
            for (String text : page.texts()) {
                if (!read.contains(text)) {
                    missed.add("page " + seed + ": " + text);
                }
            }
        });
        assertEquals(List.of(), new ArrayList<>(new TreeSet<>(wrong)));
        assertEquals(List.of(), new ArrayList<>(new TreeSet<>(missed)));
    }
}
