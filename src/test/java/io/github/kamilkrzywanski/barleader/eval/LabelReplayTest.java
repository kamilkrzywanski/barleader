/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.eval;

import io.github.kamilkrzywanski.barleader.Symbology;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LabelReplayTest {
    @Test
    void damageDoesNotChangeTheExpectedLabel() {
        for (int seed = 0; seed < 5; seed++) {
            var clean = LabelReplay.frame(seed, 0);
            var damaged = LabelReplay.frame(seed, LabelReplay.ALL);
            assertEquals(clean.label().text(), damaged.label().text());
            assertArrayEquals(damaged.pixels(), LabelReplay.frame(seed, LabelReplay.ALL).pixels());
            assertTrue(clean.matches(Symbology.valueOf(clean.label().type().name()), clean.label().text()));
            assertFalse(clean.matches(Symbology.QR_CODE, clean.label().text()));
        }
    }

    @Test
    void upcAliasAndUnlabelledStripes() {
        var upc = LabelReplay.frame(1, 0);
        assertTrue(upc.matches(Symbology.EAN_13, "0" + upc.label().text()));
        assertFalse(LabelReplay.frame(5, 0).matches(Symbology.UPC_A, upc.label().text()));
        assertTrue(LabelReplay.replay(0, 0).endsWith("\tfound"));
    }
}
