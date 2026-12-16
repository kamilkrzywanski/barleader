/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import static io.github.kamilkrzywanski.barleader.locate.dm.GridPattern.QUIET;

import java.util.ArrayList;
import java.util.List;

/** The {@link GridPattern} of each size of an Aztec Code: its bullseye, orientation marks and reference grid, and the light around it. */
final class AztecPattern {
    /** One for each side, made when first asked for; their fields are final, so a thread sees a whole one or makes it again. */
    private static final GridPattern[][] MADE = new GridPattern[2][152];
    /** The nine modules a side every bullseye has, and the thirteen of that of a full symbol. */
    static final GridPattern BULLSEYE = bullseye(4);
    static final GridPattern FULL_BULLSEYE = bullseye(6);
    /** Modules of a line of the reference grid or of a side that are correlated together. */
    private static final int PART = 6;

    private AztecPattern() {
    }

    static GridPattern of(boolean compact, int dimension) {
        GridPattern[] sizes = MADE[compact ? 0 : 1];
        GridPattern made = sizes[dimension];
        if (made == null) {
            made = make(compact, dimension);
            sizes[dimension] = made;
        }
        return made;
    }

    private static GridPattern bullseye(int reach) {
        int side = 2 * reach + 1;
        int[][] known = new int[side + 2 * QUIET][side + 2 * QUIET];
        rings(known, reach, reach);
        return new GridPattern(side, side, known, List.of(new int[]{0, 0, side, side}), 1, new double[][]{{side / 2.0, side / 2.0}});
    }

    /** The rings out to {@code reach} around module {@code c}, {@code c}: dark, light and so on from the middle. */
    private static void rings(int[][] known, int c, int reach) {
        for (int y = -reach; y <= reach; y++) {
            for (int x = -reach; x <= reach; x++) {
                known[c + y + QUIET][c + x + QUIET] = Math.max(Math.abs(x), Math.abs(y)) % 2 == 0 ? 1 : -1;
            }
        }
    }

    private static GridPattern make(boolean compact, int d) {
        int[][] known = GridPattern.unknown(d, d);
        int c = d / 2;
        List<int[]> boxes = new ArrayList<>();
        if (!compact) {
            // Lines 16 modules apart from the middle out, dark where the way from the middle is even.
            for (int line = c % 16; line < d; line += 16) {
                for (int i = 0; i < d; i++) {
                    int dark = (i - c) % 2 == 0 ? 1 : -1;
                    known[line + QUIET][i + QUIET] = dark;
                    known[i + QUIET][line + QUIET] = dark;
                }
            }
        }
        int reach = compact ? 4 : 6;
        rings(known, c, reach);
        // The marks at the corners of the mode message: three dark at the top left, two at the top right, one at the bottom right.
        int m = reach + 1;
        int[][] marks = {{-m, -m, 1}, {1 - m, -m, 1}, {-m, 1 - m, 1}, {m, -m, 1}, {m - 1, -m, -1}, {m, 1 - m, 1},
                {m, m, -1}, {m - 1, m, -1}, {m, m - 1, 1}, {-m, m, -1}, {1 - m, m, -1}, {-m, m - 1, -1}};
        for (int[] mark : marks) {
            known[c + mark[1] + QUIET][c + mark[0] + QUIET] = mark[2];
        }
        boxes.add(new int[]{c - m, c - m, c + m + 1, c + m + 1});
        if (!compact) {
            for (int line = c % 16; line < d; line += 16) {
                for (int from = 0; from < d; from += PART) {
                    int to = Math.min(d, from + PART);
                    if (line == c && to > c - m && from <= c + m || to - from < 3) {
                        continue;
                    }
                    boxes.add(new int[]{from, line, to, line + 1});
                    boxes.add(new int[]{line, from, line + 1, to});
                }
            }
        }
        // Each side with the light beside it: more of its modules are dark than of those.
        boxes.add(new int[]{0, -1, d, 1});
        boxes.add(new int[]{0, d - 1, d, d + 1});
        boxes.add(new int[]{-1, 0, 1, d});
        boxes.add(new int[]{d - 1, 0, d + 1, d});
        return new GridPattern(d, d, known, boxes, boxes.size(), new double[][]{{d / 2.0, d / 2.0}});
    }
}
