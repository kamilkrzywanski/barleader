/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.P;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Warp;

import java.util.ArrayList;
import java.util.List;

/**
 * The modules every QR Code of one dimension has alike: the finder, timing and alignment patterns and the
 * quiet zone. {@link #agreement} tells how well the gray under a grid shows them, pattern by pattern, so a
 * shadow or a glare over a part of the symbol does not count.
 */
final class QrPattern {
    /** Modules of the quiet zone kept around the symbol. */
    static final int QUIET = 2;
    /** The variance of the gray below which a pattern counts as not seen. */
    private static final double FLAT = 4;
    /** One for each version, made when first asked for; their fields are final, so a thread sees a whole one or makes it again. */
    private static final QrPattern[] MADE = new QrPattern[41];
    /** A finder pattern with its light frame, nine modules a side around its middle: the weights of {@link #finder}. */
    private static final double[] FINDER = finder();

    final int dimension;
    /** 1 dark, -1 light and 0 for a module that differs from symbol to symbol, as row and column, {@link #QUIET} more on each side. */
    final int[][] known;
    /** The patterns, each as the x and y of its modules and their darkness after a small blur, with mean 0 and square sum 1. */
    private final float[][] groups;
    /** How many of the groups, the first, are the finders, the timing patterns and the alignment pattern by the far corner. */
    private final int outer;

    static QrPattern of(int dimension) {
        int version = (dimension - 17) / 4;
        QrPattern made = MADE[version];
        if (made == null) {
            made = new QrPattern(dimension);
            MADE[version] = made;
        }
        return made;
    }

    private QrPattern(int dimension) {
        this.dimension = dimension;
        int d = dimension;
        int n = d + 2 * QUIET;
        known = new int[n][n];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                boolean inside = x >= QUIET && y >= QUIET && x < d + QUIET && y < d + QUIET;
                known[y][x] = inside ? 0 : -1;
            }
        }
        // As left, top, right and bottom, the last two past the end. A finder goes with the light modules around it.
        List<int[]> boxes = new ArrayList<>();
        squares(3, 3, 4);
        squares(d - 4, 3, 4);
        squares(3, d - 4, 4);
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
        outer = boxes.size() + (last == 0 ? 0 : 1);
        for (int j = centres.length - 1; j >= 0; j--) {
            for (int i = centres.length - 1; i >= 0; i--) {
                int x = centres[i];
                int y = centres[j];
                if (x == 6 && (y == 6 || y == last) || y == 6 && x == last) {
                    continue;
                }
                squares(x, y, 2);
                boxes.add(new int[]{x - 2, y - 2, x + 3, y + 3});
            }
        }
        // The one dark module beside the format bits.
        known[d - 8 + QUIET][8 + QUIET] = 1;
        groups = new float[boxes.size()][];
        for (int i = 0; i < groups.length; i++) {
            groups[i] = group(boxes.get(i));
        }
    }

    /** The squares of a finder pattern, with {@code reach} 4, or of an alignment pattern, 2, around module {@code cx}, {@code cy}. */
    private void squares(int cx, int cy, int reach) {
        for (int y = -reach; y <= reach; y++) {
            for (int x = -reach; x <= reach; x++) {
                int ring = Math.max(Math.abs(x), Math.abs(y));
                boolean dark = reach == 2 ? ring != 1 : ring <= 1 || ring == 3;
                known[cy + y + QUIET][cx + x + QUIET] = dark ? 1 : -1;
            }
        }
    }

    private float[] group(int[] box) {
        int width = box[2] - box[0];
        double[] dark = new double[width * (box[3] - box[1])];
        for (int i = 0; i < dark.length; i++) {
            int x = box[0] + i % width + QUIET;
            int y = box[1] + i / width + QUIET;
            dark[i] = 2 * known[y][x] + 0.5 * (known[y][x + 1] + known[y][x - 1] + known[y + 1][x] + known[y - 1][x]);
        }
        unit(dark);
        float[] out = new float[3 * dark.length];
        for (int i = 0; i < dark.length; i++) {
            out[3 * i] = box[0] + i % width + 0.5f;
            out[3 * i + 1] = box[1] + i / width + 0.5f;
            out[3 * i + 2] = (float) dark[i];
        }
        return out;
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
        unit(dark);
        return dark;
    }

    /** {@code values} moved and scaled to mean 0 and square sum 1. */
    private static void unit(double[] values) {
        double mean = 0;
        for (double value : values) {
            mean += value / values.length;
        }
        double square = 0;
        for (int i = 0; i < values.length; i++) {
            values[i] -= mean;
            square += values[i] * values[i];
        }
        for (int i = 0; i < values.length; i++) {
            values[i] /= Math.sqrt(square);
        }
    }

    /**
     * How well the gray shows the patterns where {@code warp} puts their modules, 1 at best: the mean of the
     * correlations of each, by the root of its modules. With {@code rough} only the outer patterns count, all
     * that fixes the corners of the symbol; the others are many in a large one.
     */
    double agreement(GrayU8 gray, Warp warp, boolean rough) {
        double total = 0;
        double weights = 0;
        for (int g = 0; g < (rough ? outer : groups.length); g++) {
            float[] group = groups[g];
            int n = group.length / 3;
            double sum = 0;
            double square = 0;
            double with = 0;
            for (int i = 0; i < group.length; i += 3) {
                P at = warp.apply(group[i], group[i + 1]);
                double value = gray(gray, at.x, at.y);
                sum += value;
                square += value * value;
                with += value * group[i + 2];
            }
            double weight = Math.sqrt(n);
            weights += weight;
            double spread = square - sum * sum / n;
            if (spread > FLAT * n) {
                total -= weight * with / Math.sqrt(spread);
            }
        }
        return total / weights;
    }

    /** How well the gray around {@code x}, {@code y} shows a finder pattern, 1 at best; {@code cos}, {@code sin} is one module to its right. */
    static double finder(GrayU8 gray, double x, double y, double cos, double sin) {
        // Most places are none: on a finder three of the four light modules straight from the middle are lighter than it.
        double middle = gray(gray, x, y);
        int lighter = 0;
        for (int way = 0; way < 4; way++) {
            double u = way == 0 ? 2 : way == 1 ? -2 : 0;
            double v = way == 2 ? 2 : way == 3 ? -2 : 0;
            lighter += gray(gray, x + u * cos - v * sin, y + u * sin + v * cos) > middle + 2 ? 1 : 0;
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
            double value = gray(gray, x + u * cos - v * sin, y + u * sin + v * cos);
            sum += value;
            square += value * value;
            with += value * FINDER[i];
        }
        double spread = square - sum * sum / FINDER.length;
        return spread > FLAT * FINDER.length ? -with / Math.sqrt(spread) : 0;
    }

    /** The gray at {@code x}, {@code y} between the middles of the pixels around; past the edge that of the edge. */
    static double gray(GrayU8 gray, double x, double y) {
        double px = Math.max(0, Math.min(gray.width - 1.001, x - 0.5));
        double py = Math.max(0, Math.min(gray.height - 1.001, y - 0.5));
        int x0 = (int) px;
        int y0 = (int) py;
        double fx = px - x0;
        double fy = py - y0;
        int at = gray.startIndex + y0 * gray.stride + x0;
        double above = (gray.data[at] & 255) * (1 - fx) + (gray.data[at + 1] & 255) * fx;
        at += gray.stride;
        double below = (gray.data[at] & 255) * (1 - fx) + (gray.data[at + 1] & 255) * fx;
        return above * (1 - fy) + below * fy;
    }
}
