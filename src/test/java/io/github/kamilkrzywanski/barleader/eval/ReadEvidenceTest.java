/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.eval;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.Symbology;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReadEvidenceTest {
    @Test
    void matchesAliasesWithoutCombiningDifferentFormats() {
        var upc = new BarcodeHit("071831007995", Symbology.UPC_A, List.of(), 0, 0.6, "fit");
        var ean = new BarcodeHit("0071831007995", Symbology.EAN_13, List.of(), 0, 0.7, "line");
        var code = new BarcodeHit("0071831007995", Symbology.CODE_128, List.of(), 0, 0.7, "line");
        assertEquals(ReadEvidence.key(upc), ReadEvidence.key(ean));
        assertNotEquals(ReadEvidence.key(upc), ReadEvidence.key(code));
    }

    @Test
    void scoresTheDecodedTextAgainstThePixels() {
        String[] fields = ReadEvidence.measure(0, 0).strip().split("\\t");
        assertEquals("right", fields[2]);
        assertTrue(Double.parseDouble(fields[6]) > 0.5);
        assertEquals("true", fields[7]);
    }
}
