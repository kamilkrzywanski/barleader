/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.P;

import java.util.Arrays;
import java.util.List;

/**
 * Patches of a gray image with edges in two directions all over, as a matrix symbol has: a bar code and a line have
 * edges in one direction, and the background has none. How strong the edges have to be is tried from twice what is usual
 * on the frame up to nearly its strongest, as a symbol on a busy label parts from what is printed around it only at
 * some of them.
 */
final class EdgePatches {
    /** The side of a cell in pixels. */
    private static final int CELL = 4;
    /** The least strength of the weaker direction in a cell, the square of a step of gray per pixel. */
    private static final double LEAST = 20;
    private static final double STEP = 2;
    /** The last threshold as a share of the strongest cells, leaving one in a thousand out. */
    private static final double TOP = 0.6;
    /** Every how many cells the usual and the strongest one are taken from. */
    private static final int SAMPLE = 7;
    /** The fewest cells of a patch, and the most along a side: a larger one is found on a smaller copy. */
    private static final int FEWEST = 9;
    private static final int MOST_LONG = 50;
    /** The longest patch, as its length over its width, and the least of its rectangle it has to fill. */
    private static final double LONGEST = 4.5;
    private static final double FILLED = 0.9;
    /** How strong the edges of a line across a patch are while it is part of the symbol, in those of the lines in the middle, and how many lines may be weaker. */
    private static final double EXTENT = 0.5;
    private static final int GAP = 3;
    private static final int MIDDLE = 12;
    /** The least side of a rectangle in pixels. */
    private static final int LEAST_SIDE = 8;

    /** The bounds of a patch in pixels of the copy halved {@code level} times, and how much it stands out. */
    record Patch(int level, int x0, int y0, int x1, int y1, double weight) {
        private boolean same(Patch other) {
            return level == other.level && Math.abs(x0 - other.x0) <= CELL && Math.abs(x1 - other.x1) <= CELL
                    && Math.abs(y0 - other.y0) <= CELL && Math.abs(y1 - other.y1) <= CELL;
        }
    }

    private final int columns;
    private final int rows;
    private final int level;
    private final double[] energy;
    /** The number of the last threshold a cell was taken at. */
    private final int[] taken;
    private final int[] stack;
    private final List<Patch> out;

    private EdgePatches(GrayU8 view, int level, List<Patch> out) {
        this.columns = view.width / CELL;
        this.rows = view.height / CELL;
        this.level = level;
        this.out = out;
        energy = energy(view, columns, rows);
        taken = new int[energy.length];
        stack = new int[energy.length];
    }

    /** Adds the patches of {@code view}, the frame halved {@code level} times, to {@code out}. */
    static void find(GrayU8 view, int level, List<Patch> out) {
        if (view.width < 4 * CELL || view.height < 4 * CELL) {
            return;
        }
        EdgePatches patches = new EdgePatches(view, level, out);
        double[] sorted = new double[(patches.energy.length + SAMPLE - 1) / SAMPLE];
        for (int i = 0; i < sorted.length; i++) {
            sorted[i] = patches.energy[SAMPLE * i];
        }
        Arrays.sort(sorted);
        double most = TOP * sorted[(int) (sorted.length * 0.999)];
        int round = 0;
        for (double least = Math.max(LEAST, 2 * sorted[sorted.length / 2]); least < most; least *= STEP) {
            patches.above(least, ++round);
        }
    }

    /** For each cell the smaller eigenvalue of the structure tensor of it and those around it, per pixel. */
    private static double[] energy(GrayU8 view, int columns, int rows) {
        int[] xx = new int[columns * rows];
        int[] yy = new int[columns * rows];
        int[] xy = new int[columns * rows];
        int width = columns * CELL;
        int[] dx = new int[width];
        int[] dy = new int[width];
        int[] sumX = new int[width];
        int[] sumY = new int[width];
        int[] both = new int[width];
        // One array a loop: so each runs on vectors.
        for (int y = 1; y < Math.min(view.height - 1, rows * CELL); y++) {
            steps(view, y, dx, dy);
            add(sumX, dx, dx);
            add(sumY, dy, dy);
            add(both, dx, dy);
            if (y % CELL == CELL - 1 || y == view.height - 2) {
                int cells = y / CELL * columns;
                take(sumX, xx, cells, columns);
                take(sumY, yy, cells, columns);
                take(both, xy, cells, columns);
            }
        }
        around(xx, columns, rows);
        around(yy, columns, rows);
        around(xy, columns, rows);
        double[] energy = new double[columns * rows];
        for (int y = 0; y < rows; y++) {
            int high = y == 0 || y == rows - 1 ? 2 : 3;
            for (int x = 0; x < columns; x++) {
                int cell = y * columns + x;
                double a = xx[cell];
                double b = yy[cell];
                double c = xy[cell];
                int count = high * (x == 0 || x == columns - 1 ? 2 : 3);
                energy[cell] = (a + b - Math.sqrt((a - b) * (a - b) + 4 * c * c)) / (2.0 * count * CELL * CELL);
            }
        }
        return energy;
    }

    /** How much lighter the gray gets across and down at each pixel of row {@code y} but the first and, where the cells reach it, the last. */
    private static void steps(GrayU8 view, int y, int[] dx, int[] dy) {
        byte[] data = view.data;
        int row = view.startIndex + y * view.stride;
        int end = Math.min(view.width - 1, dx.length);
        for (int x = 1; x < end; x++) {
            dx[x] = (data[row + x + 1] & 255) - (data[row + x - 1] & 255);
        }
        int above = row - view.stride;
        int below = row + view.stride;
        for (int x = 1; x < end; x++) {
            dy[x] = (data[below + x] & 255) - (data[above + x] & 255);
        }
    }

    private static void add(int[] sum, int[] one, int[] two) {
        for (int x = 0; x < sum.length; x++) {
            sum[x] += one[x] * two[x];
        }
    }

    /** Moves the {@code sums} of the pixels of a row of cells to {@code cells}. */
    private static void take(int[] sums, int[] cells, int from, int columns) {
        for (int cell = 0; cell < columns; cell++) {
            int x = cell * CELL;
            cells[from + cell] = sums[x] + sums[x + 1] + sums[x + 2] + sums[x + 3];
        }
        Arrays.fill(sums, 0);
    }

    /** Makes each of {@code values} the sum of itself and those beside it, rows first. */
    private static void around(int[] values, int columns, int rows) {
        for (int y = 0; y < rows; y++) {
            int row = y * columns;
            int before = 0;
            for (int x = 0; x < columns; x++) {
                int here = values[row + x];
                values[row + x] = before + here + (x < columns - 1 ? values[row + x + 1] : 0);
                before = here;
            }
        }
        int[] above = new int[columns];
        for (int y = 0; y < rows; y++) {
            int row = y * columns;
            int below = y < rows - 1 ? columns : 0;
            for (int x = 0; x < columns; x++) {
                int here = values[row + x];
                values[row + x] = above[x] + here + (below > 0 ? values[row + below + x] : 0);
                above[x] = here;
            }
        }
    }

    /** Adds the patches of connected cells stronger than {@code least} that fill a rectangle, at any angle. */
    private void above(double least, int round) {
        for (int start = 0; start < energy.length; start++) {
            if (energy[start] < least || taken[start] == round) {
                continue;
            }
            int top = 0;
            stack[top++] = start;
            taken[start] = round;
            int count = 0;
            int x0 = columns;
            int y0 = rows;
            int x1 = 0;
            int y1 = 0;
            double sum = 0;
            double sx = 0;
            double sy = 0;
            double sxx = 0;
            double syy = 0;
            double sxy = 0;
            while (top > 0) {
                int at = stack[--top];
                int x = at % columns;
                int y = at / columns;
                count++;
                sum += energy[at];
                x0 = Math.min(x0, x);
                x1 = Math.max(x1, x);
                y0 = Math.min(y0, y);
                y1 = Math.max(y1, y);
                sx += x;
                sy += y;
                sxx += x * x;
                syy += y * y;
                sxy += x * y;
                top = x > 0 ? push(at - 1, least, round, top) : top;
                top = x < columns - 1 ? push(at + 1, least, round, top) : top;
                top = y > 0 ? push(at - columns, least, round, top) : top;
                top = y < rows - 1 ? push(at + columns, least, round, top) : top;
            }
            if (count < FEWEST || Math.max(x1 - x0, y1 - y0) >= MOST_LONG) {
                continue;
            }
            // The spread of the cells along and across the patch; that of a full rectangle is a twelfth of its side squared.
            double a = sxx / count - sx / count * sx / count + 1 / 12.0;
            double b = syy / count - sy / count * sy / count + 1 / 12.0;
            double c = sxy / count - sx / count * sy / count;
            double apart = Math.sqrt((a - b) * (a - b) + 4 * c * c);
            double along = (a + b + apart) / 2;
            double across = (a + b - apart) / 2;
            if (along > LONGEST * LONGEST * across || count < FILLED * 12 * Math.sqrt(along * across)) {
                continue;
            }
            Patch patch = new Patch(level, x0 * CELL, y0 * CELL, (x1 + 1) * CELL, (y1 + 1) * CELL, sum / Math.sqrt(count));
            if (out.stream().noneMatch(patch::same)) {
                out.add(patch);
            }
        }
    }

    private int push(int cell, double least, int round, int top) {
        if (energy[cell] >= least && taken[cell] != round) {
            taken[cell] = round;
            stack[top++] = cell;
        }
        return top;
    }

    /** The corners of the rectangle the edges of {@code patch} fill, clockwise, in pixels of its copy {@code view}; null where they end nowhere. */
    static P[] rectangle(GrayU8 view, Patch patch) {
        int x0 = Math.max(1, patch.x0 - CELL);
        int y0 = Math.max(1, patch.y0 - CELL);
        int x1 = Math.min(view.width - 1, patch.x1 + CELL);
        int y1 = Math.min(view.height - 1, patch.y1 + CELL);
        double angle = angle(view, x0, y0, x1, y1);
        double cos = Math.cos(angle);
        double sin = Math.sin(angle);
        double cx = (patch.x0 + patch.x1) / 2.0;
        double cy = (patch.y0 + patch.y1) / 2.0;
        int reach = (int) Math.ceil(Math.hypot(x1 - x0, y1 - y0) / 2) + 2;
        // Once over the whole patch, then over the lines between the ends found, without what is printed beside them.
        int[] u = {-reach, reach};
        int[] v = {-reach, reach};
        for (int pass = 0; pass < 2; pass++) {
            double[] across = new double[2 * reach + 1];
            double[] down = new double[2 * reach + 1];
            for (int y = y0; y < y1; y++) {
                int row = view.startIndex + y * view.stride;
                for (int x = x0; x < x1; x++) {
                    double px = x + 0.5 - cx;
                    double py = y + 0.5 - cy;
                    double pu = cos * px + sin * py;
                    double pv = -sin * px + cos * py;
                    if (pu < u[0] - pass || pu > u[1] + pass || pv < v[0] - pass || pv > v[1] + pass) {
                        continue;
                    }
                    int dx = (view.data[row + x + 1] & 255) - (view.data[row + x - 1] & 255);
                    int dy = (view.data[row + x + view.stride] & 255) - (view.data[row + x - view.stride] & 255);
                    double size = Math.sqrt(dx * dx + dy * dy);
                    across[(int) Math.round(pu) + reach] += size;
                    down[(int) Math.round(pv) + reach] += size;
                }
            }
            u = extent(across);
            v = extent(down);
            if (u == null || v == null) {
                return null;
            }
        }
        P[] corners = new P[4];
        for (int i = 0; i < 4; i++) {
            double pu = u[i == 0 || i == 3 ? 0 : 1];
            double pv = v[i < 2 ? 0 : 1];
            corners[i] = new P(cx + cos * pu - sin * pv, cy + sin * pu + cos * pv);
        }
        return corners;
    }

    /** The angle of the edges up to a quarter turn: the fourth power of a gradient, as a complex number, is the same for all four directions of a grid. */
    private static double angle(GrayU8 view, int x0, int y0, int x1, int y1) {
        double re = 0;
        double im = 0;
        for (int y = y0; y < y1; y++) {
            int row = view.startIndex + y * view.stride;
            for (int x = x0; x < x1; x++) {
                double dx = (view.data[row + x + 1] & 255) - (view.data[row + x - 1] & 255);
                double dy = (view.data[row + x + view.stride] & 255) - (view.data[row + x - view.stride] & 255);
                double size = dx * dx + dy * dy;
                if (size > 0) {
                    double a = dx * dx - dy * dy;
                    double b = 2 * dx * dy;
                    re += (a * a - b * b) / size;
                    im += 2 * a * b / size;
                }
            }
        }
        return Math.atan2(im, re) / 4;
    }

    /** The first and the last line, from the middle one of {@code profile}, up to where the edges end; null when they are too near. */
    private static int[] extent(double[] profile) {
        int middle = profile.length / 2;
        double[] inner = Arrays.copyOfRange(profile, Math.max(0, middle - MIDDLE), Math.min(profile.length, middle + MIDDLE + 1));
        Arrays.sort(inner);
        double least = EXTENT * inner[inner.length / 2];
        if (least <= 0) {
            return null;
        }
        int from = end(profile, middle, -1, least);
        int to = end(profile, middle, 1, least);
        return to - from < LEAST_SIDE ? null : new int[]{from - middle, to - middle};
    }

    private static int end(double[] profile, int middle, int way, double least) {
        int last = middle;
        int gap = 0;
        for (int at = middle; at >= 0 && at < profile.length && gap < GAP; at += way) {
            if (profile[at] >= least) {
                last = at;
                gap = 0;
            } else {
                gap++;
            }
        }
        return last;
    }
}
