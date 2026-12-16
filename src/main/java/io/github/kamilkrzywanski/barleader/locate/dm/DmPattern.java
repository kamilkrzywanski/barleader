/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import static io.github.kamilkrzywanski.barleader.locate.dm.GridPattern.QUIET;

import java.util.ArrayList;
import java.util.List;

/** The {@link GridPattern} of each size of a Data Matrix: the solid L and the clock track around each of its regions, and the quiet zone. */
final class DmPattern {
    private static final int[][] SIZES = DmDecoder.sizes();
    private static final GridPattern[] MADE = new GridPattern[SIZES.length];
    /** Modules of a side that are correlated together. */
    private static final int PART = 6;

    private DmPattern() {
    }

    static int count() {
        return SIZES.length;
    }

    static int width(int size) {
        return SIZES[size][1];
    }

    static int height(int size) {
        return SIZES[size][0];
    }

    static GridPattern of(int size) {
        GridPattern made = MADE[size];
        if (made == null) {
            made = make(SIZES[size]);
            MADE[size] = made;
        }
        return made;
    }

    private static GridPattern make(int[] size) {
        int height = size[0];
        int width = size[1];
        int regionHeight = size[2] + 2;
        int regionWidth = size[3] + 2;
        int[][] known = GridPattern.unknown(width, height);
        for (int top = 0; top < height; top += regionHeight) {
            for (int left = 0; left < width; left += regionWidth) {
                int bottom = top + regionHeight - 1;
                int right = left + regionWidth - 1;
                for (int x = left; x <= right; x++) {
                    known[top + QUIET][x + QUIET] = (x - left) % 2 == 0 ? 1 : -1;
                }
                for (int y = top; y <= bottom; y++) {
                    known[y + QUIET][right + QUIET] = (bottom - y) % 2 == 0 ? 1 : -1;
                    known[y + QUIET][left + QUIET] = 1;
                }
                for (int x = left; x <= right; x++) {
                    known[bottom + QUIET][x + QUIET] = 1;
                }
            }
        }
        // Each line with the one beside it: around the symbol the quiet zone, inside the track of the region before.
        List<int[]> boxes = new ArrayList<>();
        row(boxes, -1, width);
        row(boxes, height - 1, width);
        column(boxes, -1, height);
        column(boxes, width - 1, height);
        int outer = boxes.size();
        for (int top = regionHeight; top < height; top += regionHeight) {
            row(boxes, top - 1, width);
        }
        for (int left = regionWidth; left < width; left += regionWidth) {
            column(boxes, left - 1, height);
        }
        double[][] anchors = {{0, 0}, {width, 0}, {0, height}, {width, height}, {width / 2.0, 0}, {width / 2.0, height}, {0, height / 2.0}, {width, height / 2.0}};
        return new GridPattern(width, height, known, boxes, outer, anchors);
    }

    /** Rows {@code top} and the next, in parts. */
    private static void row(List<int[]> boxes, int top, int width) {
        int parts = Math.max(1, (int) Math.round(width / (double) PART));
        for (int i = 0; i < parts; i++) {
            boxes.add(new int[]{i * width / parts, top, (i + 1) * width / parts, top + 2});
        }
    }

    private static void column(List<int[]> boxes, int left, int height) {
        int parts = Math.max(1, (int) Math.round(height / (double) PART));
        for (int i = 0; i < parts; i++) {
            boxes.add(new int[]{left, i * height / parts, left + 2, (i + 1) * height / parts});
        }
    }
}
