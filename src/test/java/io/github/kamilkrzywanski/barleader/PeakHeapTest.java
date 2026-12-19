/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.eval.PeakHeap;
import io.github.kamilkrzywanski.barleader.eval.PeakHeap.Scenario;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Large frames read in a heap pinned about a seventh above what they need, each in a JVM of its own ({@link PeakHeap}),
 * so that a change that keeps more frames, or wider ones, fails here and not on a phone (issue 72, docs/ARCHITECTURE.md).
 *
 * <p>The least heap each read needed when it was pinned, G1 on JDK 17, 21 and 25, the most of the three, and what
 * 0.5.0 needed on JDK 25: 119 and 231 MB for the QR code on {@code parallel()}, 75 and 135 MB for the page of print one
 * piece at a time, 95 and 175 MB on {@code parallel()}, and 163 and 267 MB for the page in aggressive mode, which
 * JDK 17 needs most. A limit that fails after a change is raised only with the reason in the change: find the least
 * heap again with {@code PeakHeap --least}.
 */
class PeakHeapTest {
    @Test
    void aQrCodeOnALargeFrameReadsOnTheParallelReaderInLittleHeap() throws Exception {
        assertReadsWithin(Scenario.FAST_ALL_PARALLEL_QR, 140);
    }

    @Test
    void aPageOfPrintReadsOnePieceAtATimeInLittleHeap() throws Exception {
        assertReadsWithin(Scenario.FAST_ALL_SEQUENTIAL_PRINT, 88);
    }

    @Test
    void aPageOfPrintReadsOnTheParallelReaderInLittleHeap() throws Exception {
        assertReadsWithin(Scenario.FAST_ALL_PARALLEL_PRINT, 112);
    }

    @Test
    void aPageOfPrintReadsInAggressiveModeInLittleHeap() throws Exception {
        assertReadsWithin(Scenario.AGGRESSIVE_ALL_SEQUENTIAL_PRINT, 188);
    }

    private static void assertReadsWithin(Scenario scenario, int megabytes) throws Exception {
        String expected = ("OK " + String.join(" ;; ", scenario.expected())).trim();
        assertEquals(expected, PeakHeap.inJvm(scenario, megabytes), scenario + " with -Xmx" + megabytes + "m");
    }
}
