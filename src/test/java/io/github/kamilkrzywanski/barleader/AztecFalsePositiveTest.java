/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.eval.BesideFrame;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AztecFalsePositiveTest {
    @Test
    void damagedCompactCoreMustNotHideTheAztecBehindARune() {
        // Illumination used to return the centre as Rune 227 before the trace read the payload.
        BesideFrame frame = new BesideFrame(BarcodeType.AZTEC, 652);
        byte[] image = frame.luminance();
        for (ReadOptions mode : List.of(ReadOptions.fast(), ReadOptions.aggressive())) {
            ReadOptions all = mode.findAll(true).timeBudgetMillis(Long.MAX_VALUE);
            List<BarcodeHit> hits = BarcodeReader.sequential().read(image, BesideFrame.WIDTH, BesideFrame.HEIGHT, all);
            assertEquals(List.of(frame.linearText(), frame.text()), hits.stream().map(BarcodeHit::text).toList());
            assertEquals(Symbology.AZTEC, hits.get(1).symbology());
            assertEquals(hits, BarcodeReader.parallel().read(image, BesideFrame.WIDTH, BesideFrame.HEIGHT, all));
        }
    }
}
