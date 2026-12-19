/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Bits;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

/** The runs of a row read a word at a time are the runs pixel by pixel: white first, a white run of 0 before a black start and after a black end. */
class QrCursorTest {
    @Test
    void runsOfARowAreThoseOfItsPixels() {
        Random random = new Random(9);
        for (int width : new int[]{1, 2, 63, 64, 65, 129, 300}) {
            for (int k = 0; k < 40; k++) {
                Bits bits = new Bits(width, 1);
                int runLength = 1 + random.nextInt(k % 2 == 0 ? 3 : 90);
                boolean black = random.nextBoolean();
                for (int x = 0; x < width; x++) {
                    if (x % runLength == 0 && random.nextBoolean()) {
                        black = !black;
                    }
                    if (black) {
                        bits.set(x, 0);
                    }
                }
                int[] expected = new int[width + 3];
                int count = pixelByPixel(bits, expected);
                int[] actual = new int[width + 3];
                int got = QrCursor.patternRow(bits, 0, actual);
                assertArrayEquals(Arrays.copyOf(expected, count), Arrays.copyOf(actual, got), "width " + width);
            }
        }
    }

    private static int pixelByPixel(Bits image, int[] runs) {
        int count = 0;
        boolean black = image.get(0, 0);
        if (black) {
            runs[count++] = 0;
        }
        int length = 1;
        for (int x = 1; x < image.width; x++) {
            boolean next = image.get(x, 0);
            if (next != black) {
                runs[count++] = length;
                length = 1;
                black = next;
            } else {
                length++;
            }
        }
        runs[count++] = length;
        if (black) {
            runs[count++] = 0;
        }
        return count;
    }
}
