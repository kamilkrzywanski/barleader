/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** The top band of a sweep angle is the band {@link LinearBand#pick} with a limit of one puts first. */
class BandTopTest {

    @Test
    void columnCountsSurviveBothSignedAndUnsignedByteWraps() {
        int[] column = new int[4];
        byte[] sums = new byte[4 * 301];
        int[] above = {120, 250, 255, 0};
        int[] changes = {40, 17, 1, 0};
        for (int x = 0; x < column.length; x++) {
            sums[260 * 4 + x] = (byte) above[x];
            sums[300 * 4 + x] = (byte) (above[x] + changes[x]);
        }
        LinearBand.bandColumns(column, sums, 260, 40);
        assertArrayEquals(changes, column);
    }

    @Test
    void theFirstBandOfTheHighestScoreWithManyTies() {
        Random random = new Random(41);
        for (int k = 0; k < 2000; k++) {
            List<LinearBand.Band> bands = new ArrayList<>();
            int count = random.nextInt(k % 10 == 0 ? 3 : 300);
            int spread = 1 + random.nextInt(k % 3 == 0 ? 3 : 1000);
            for (int i = 0; i < count; i++) {
                int y0 = random.nextInt(400);
                bands.add(new LinearBand.Band(y0, y0 + 8 + random.nextInt(40), 0, 100,
                        random.nextInt(spread) - spread / 4, random.nextInt(spread) - spread / 4));
            }
            for (boolean pitch : new boolean[]{false, true}) {
                List<LinearBand.Band> picked = LinearBand.pick(bands, 1, pitch);
                if (picked.isEmpty()) {
                    assertNull(LinearBand.top(bands, pitch));
                } else {
                    assertSame(picked.get(0), LinearBand.top(bands, pitch));
                }
            }
        }
    }
}
