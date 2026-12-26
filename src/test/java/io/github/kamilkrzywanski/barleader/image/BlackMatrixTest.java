/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.image;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** A black matrix a bit a pixel gives back the rows it was made of, by pixel, row and column, and turns them as the rows would turn. */
class BlackMatrixTest {
    @Test
    void theLastEightPixelsCanShareAWordWithThePreviousBlockOrCrossIntoTheNext() {
        for (int x = 56; x <= 64; x++) {
            for (int bits = 0; bits < 256; bits++) {
                BlackMatrix matrix = BlackMatrix.blank(x + 8, 2);
                matrix.set(63, 1);
                matrix.setEightBits(x, 1, bits);
                boolean[] expected = new boolean[x + 8];
                expected[63] = true;
                for (int i = 0; i < 8; i++) {
                    expected[x + i] |= (bits & (1 << i)) != 0;
                }
                assertArrayEquals(expected, matrix.row(1));
            }
        }
    }

    @Test
    void keepsAndTurnsEveryPixel() {
        Random random = new Random(5);
        for (int width : new int[]{1, 7, 63, 64, 65, 127, 128, 130, 200}) {
            for (int height : new int[]{1, 3, 64, 70}) {
                boolean[][] rows = new boolean[height][width];
                for (boolean[] row : rows) {
                    for (int x = 0; x < width; x++) {
                        row[x] = random.nextInt(3) == 0;
                    }
                }
                BlackMatrix matrix = BlackMatrix.of(rows);
                String size = width + "x" + height;
                for (int y = 0; y < height; y++) {
                    assertArrayEquals(rows[y], matrix.row(y), size + " row " + y);
                    for (int x = 0; x < width; x++) {
                        assertEquals(rows[y][x], matrix.get(x, y), size);
                    }
                }
                for (int x = 0; x < width; x++) {
                    boolean[] column = matrix.column(x);
                    for (int y = 0; y < height; y++) {
                        assertEquals(rows[y][x], column[y], size + " column " + x);
                    }
                }
                BlackMatrix around = matrix.turnedAround();
                BlackMatrix left = matrix.turnedLeft();
                assertEquals(height, left.width());
                assertEquals(width, left.height());
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        assertEquals(rows[y][x], around.get(width - 1 - x, height - 1 - y), size + " around");
                        assertEquals(rows[y][x], left.get(y, width - 1 - x), size + " left");
                    }
                }
                // Nothing past the width is set, so a turn and a copy of the words stay clean.
                long[] words = around.words();
                int tail = width & 63;
                for (int y = 0; tail != 0 && y < height; y++) {
                    assertEquals(0, words[y * around.stride() + around.stride() - 1] >>> tail, size + " tail");
                }
            }
        }
        assertNull(BlackMatrix.of(new boolean[][]{new boolean[4], new boolean[5]}));
        assertNull(BlackMatrix.of(new boolean[0][]));
    }
}
