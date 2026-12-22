/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.eval;

import io.github.kamilkrzywanski.barleader.eval.AttemptStudy.Trial;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AttemptStudyTest {
    @Test
    void skipsAQuickButWrongProbe() {
        var bad = new Trial(1.25, 1, 100, 2, "A", "B", "A");
        var good = new Trial(2, 1, 100, 2, "C", "C", "C");
        assertEquals(1.3, AttemptStudy.learn(List.of(bad, good)));
        assertEquals(Double.POSITIVE_INFINITY, AttemptStudy.learn(List.of(bad)));
    }

    @Test
    void chargesMissesAndFeatureExtraction() {
        var miss = new Trial(2, 5, 80, 10, "A", "", "A");
        var gain = new Trial(2, 5, 80, 65, "C", "C", "C");
        assertEquals(95, miss.cost(2));
        assertEquals("A", miss.result(2));
        assertEquals(Double.POSITIVE_INFINITY, AttemptStudy.learn(List.of(miss, gain)));
    }
}
