/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.eval;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShortEanTest {
    private static final int SIDE = LabelReplay.SIDE;

    @Test
    void shortFitsOnRandomStripesNeedToMatchThePixels() {
        check(805031, 3, 0);
        check(4434851, 3, 0);
        check(4431515, 7, 0);
        check(4441685, 3, 1);
    }

    @Test
    void aChecksumAloneDoesNotJustifyReplacingDamagedDigits() {
        check(4441260, 23, 1);
        check(4441363, 7, 2);
    }

    @Test
    void narrowLabelsThatMatchTheOriginalPixelsStillRead() {
        for (int seed : new int[]{4436011, 4441764}) {
            var frame = LabelReplay.frame(seed, 39);
            var hits = read(frame, 1);
            assertEquals(1, hits.size());
            var hit = hits.get(0);
            assertTrue(frame.matches(hit.symbology(), hit.text()), () -> seed + " " + hit);
        }
    }

    private static void check(int seed, int mask, int rotations) {
        var frame = LabelReplay.frame(seed, mask);
        var hits = read(frame, rotations);
        assertTrue(hits.stream().allMatch(h -> frame.matches(h.symbology(), h.text())), () -> seed + " " + hits);
    }

    private static List<BarcodeHit> read(LabelReplay.Frame frame, int rotations) {
        byte[] image = frame.pixels();
        for (int i = 0; i < rotations; i++) {
            byte[] copy = new byte[image.length];
            for (int y = 0; y < SIDE; y++) {
                for (int x = 0; x < SIDE; x++) {
                    copy[x * SIDE + SIDE - y - 1] = image[y * SIDE + x];
                }
            }
            image = copy;
        }
        return BarcodeReader.sequential().read(image, SIDE, SIDE, ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE));
    }
}
