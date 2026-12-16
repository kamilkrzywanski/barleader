/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import static io.github.kamilkrzywanski.barleader.locate.dm.GridPattern.QUIET;

import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.util.ArrayList;
import java.util.List;

/** The {@link GridPattern} of each size of a QR Code, its finder, timing and alignment patterns, and the gray of a finder pattern alone. */
final class QrPattern {
    /** One for each version, made when first asked for; their fields are final, so a thread sees a whole one or makes it again. */
    private static final GridPattern[] MADE = new GridPattern[41];
    /** A finder pattern with its light frame, nine modules a side around its middle: the weights of {@link #finder}. */
    private static final double[] FINDER = finder();

    private QrPattern() {
    }

    static GridPattern of(int dimension) {
        int version = (dimension - 17) / 4;
        GridPattern made = MADE[version];
        if (made == null) {
            made = make(dimension);
            MADE[version] = made;
        }
        return made;
    }

    private static GridPattern make(int d) {
        int[][] known = GridPattern.unknown(d, d);
        // As left, top, right and bottom, the last two past the end. A finder goes with the light modules around it.
        List<int[]> boxes = new ArrayList<>();
        squares(known, 3, 3, 4);
        squares(known, d - 4, 3, 4);
        squares(known, 3, d - 4, 4);
        boxes.add(new int[]{-1, -1, 8, 8});
        boxes.add(new int[]{d - 8, -1, d + 1, 8});
        boxes.add(new int[]{-1, d - 8, 8, d + 1});
        for (int i = 8; i < d - 8; i++) {
            known[6 + QUIET][i + QUIET] = i % 2 == 0 ? 1 : -1;
            known[i + QUIET][6 + QUIET] = i % 2 == 0 ? 1 : -1;
        }
        for (int i = 8; i + 4 <= d - 8; i += 6) {
            int end = Math.min(i + 6, d - 8);
            boxes.add(new int[]{i, 6, end, 7});
            boxes.add(new int[]{6, i, 7, end});
        }
        int[] centres = QrDecoder.alignmentCenters((d - 17) / 4);
        int last = centres.length == 0 ? 0 : centres[centres.length - 1];
        int outer = boxes.size() + (last == 0 ? 0 : 1);
        for (int j = centres.length - 1; j >= 0; j--) {
            for (int i = centres.length - 1; i >= 0; i--) {
                int x = centres[i];
                int y = centres[j];
                if (x == 6 && (y == 6 || y == last) || y == 6 && x == last) {
                    continue;
                }
                squares(known, x, y, 2);
                boxes.add(new int[]{x - 2, y - 2, x + 3, y + 3});
            }
        }
        // The one dark module beside the format bits.
        known[d - 8 + QUIET][8 + QUIET] = 1;
        return new GridPattern(d, d, known, boxes, outer, new double[][]{{3.5, 3.5}, {d - 3.5, 3.5}, {3.5, d - 3.5}});
    }

    /** The squares of a finder pattern, with {@code reach} 4, or of an alignment pattern, 2, around module {@code cx}, {@code cy}. */
    private static void squares(int[][] known, int cx, int cy, int reach) {
        for (int y = -reach; y <= reach; y++) {
            for (int x = -reach; x <= reach; x++) {
                int ring = Math.max(Math.abs(x), Math.abs(y));
                boolean dark = reach == 2 ? ring != 1 : ring <= 1 || ring == 3;
                known[cy + y + QUIET][cx + x + QUIET] = dark ? 1 : -1;
            }
        }
    }

    private static double[] finder() {
        int[][] square = new int[11][11];
        for (int y = 0; y < 11; y++) {
            for (int x = 0; x < 11; x++) {
                int ring = Math.max(Math.abs(x - 5), Math.abs(y - 5));
                square[y][x] = ring <= 1 || ring == 3 ? 1 : -1;
            }
        }
        double[] dark = new double[81];
        for (int i = 0; i < dark.length; i++) {
            int x = i % 9 + 1;
            int y = i / 9 + 1;
            dark[i] = 2 * square[y][x] + 0.5 * (square[y][x - 1] + square[y][x + 1] + square[y - 1][x] + square[y + 1][x]);
        }
        GridPattern.unit(dark);
        return dark;
    }

    /** How well the gray around {@code x}, {@code y} shows a finder pattern, 1 at best; {@code cos}, {@code sin} is one module to its right. */
    static double finder(GrayU8 gray, double x, double y, double cos, double sin) {
        // Most places are none: on a finder three of the four light modules straight from the middle are lighter than it.
        double middle = GridPattern.gray(gray, x, y);
        int lighter = 0;
        for (int way = 0; way < 4; way++) {
            double u = way == 0 ? 2 : way == 1 ? -2 : 0;
            double v = way == 2 ? 2 : way == 3 ? -2 : 0;
            lighter += GridPattern.gray(gray, x + u * cos - v * sin, y + u * sin + v * cos) > middle + 2 ? 1 : 0;
            if (lighter + 3 - way < 3) {
                return 0;
            }
        }
        double sum = 0;
        double square = 0;
        double with = 0;
        for (int i = 0; i < FINDER.length; i++) {
            int u = i % 9 - 4;
            int v = i / 9 - 4;
            double value = GridPattern.gray(gray, x + u * cos - v * sin, y + u * sin + v * cos);
            sum += value;
            square += value * value;
            with += value * FINDER[i];
        }
        double spread = square - sum * sum / FINDER.length;
        return spread > GridPattern.FLAT * FINDER.length ? -with / Math.sqrt(spread) : 0;
    }
}
