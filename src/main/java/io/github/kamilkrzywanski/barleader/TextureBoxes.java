/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.Geometry;
import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Where a frame looks like a matrix symbol before anything reads it: a compact, about square patch with
 * edges in two directions. A linear symbol has edges in one direction, and a line of text is long. It is
 * the only sign a Data Matrix gives: it has no finder ring and no bullseye.
 *
 * <p>The frame, box-averaged to a shorter side of about {@link #SIDE} pixels, is cut into cells of
 * {@link #CELL} pixels. The smaller eigenvalue of the structure tensor of three by three cells, the
 * gradient energy across the direction with most, is large only where edges run both ways. Cells well
 * above the median of the frame that touch make a patch, and its second moments tell its shape whichever
 * way it is turned.
 *
 * <p>On 600 synthetic frames with a Data Matrix turned, blurred, faint and in noise beside a sharp linear
 * symbol a patch lies on 330 of the 365 that aggressive mode read without it. On our photos a frame shows
 * one patch on average, half of them none, and the patches take 2.5% of it: most are short words and logos.
 * The normal search rejects rectangles as long as words. A separate, bounded Data Matrix search
 * admits small isolated rectangles on pages that already yielded one Data Matrix.
 */
final class TextureBoxes {
    /** About the shorter side of the reduced frame, in pixels. */
    private static final int SIDE = 700;
    private static final int CELL = 8;
    /** How far above the median cell of the frame a cell has to be. */
    private static final double OVER_MEDIAN = 2.5;
    /** The least energy of a cell, per pixel: the noise of a flat frame stays below it. */
    private static final double LEAST = 20;
    /** A finer grid keeps small modules on sheets. Limit both the fitting cost and the size of print blocks. */
    private static final int SHEET_SIDE = 1000;
    private static final int SMALL_SIDE = 256;
    private static final double FAINT_LEAST = 3;
    private static final double SMALL_MEDIAN = 1.6;
    private static final double FAINT_MEDIAN = 1.4;
    private static final double NOISY_MEDIAN = 1.15;

    /** Minimum cell count, mean over the threshold, maximum aspect ratio and minimum fill. */
    private record Shape(int cells, double mean, double longest, double compact) {
        static final Shape NORMAL = new Shape(12, 1.1, 1.25, 0.92);
        static final Shape SMALL = new Shape(7, 1, 1.5, 0.8);
        static final Shape SHEET = new Shape(7, 1, 4, 0.8);
    }

    private TextureBoxes() {
    }

    /** A patch: its bounds in the frame and its weight, the energy of its cells over the threshold. */
    record Box(int x0, int y0, int x1, int y1, double weight) {
    }

    /** Faint-only patches are reserved for QR and Aztec. Keep the Data Matrix search at its original threshold. */
    record Candidates(List<Box> normal, List<Box> small, boolean faintOnly) {
    }

    /** The patches of {@code gray}, the heaviest first. */
    static List<Box> find(GrayU8 gray) {
        return grid(gray, factor(gray, SIDE)).normal();
    }

    /** Share the gradient calculation unless the sheet needs a finer grid. */
    static Candidates candidates(GrayU8 gray, boolean sheet, boolean besideLinear) {
        int factor = factor(gray, SIDE);
        int finer = sheet ? factor(gray, SHEET_SIDE) : factor;
        if (finer != factor) {
            List<Box> small = grid(gray, finer).small(true);
            return new Candidates(find(gray), small, false);
        }
        Grid grid = grid(gray, factor);
        List<Box> small = grid.small(sheet);
        // Noise can split a faint symbol into pieces at the usual threshold. Only look
        // again when no small patch survived, before the normal pass consumes the grid.
        boolean faintOnly = besideLinear && small.isEmpty() && SMALL_MEDIAN * grid.median > FAINT_LEAST;
        if (faintOnly) {
            small = grid.isolatedBoxes(FAINT_MEDIAN * grid.median, Shape.SMALL);
            if (small.isEmpty() && FAINT_MEDIAN * grid.median > FAINT_LEAST) {
                small = grid.isolatedBoxes(NOISY_MEDIAN * grid.median, Shape.SMALL);
            }
        }
        return new Candidates(grid.normal(), small, faintOnly);
    }

    private static int factor(GrayU8 gray, int side) {
        return Math.max(1, Math.min(gray.width, gray.height) / side);
    }

    private static Grid grid(GrayU8 gray, int factor) {
        GrayU8 view = factor == 1 ? gray : Geometry.boxDownscaled(gray, factor).image();
        int columns = view.width / CELL;
        int rows = view.height / CELL;
        if (columns < 4 || rows < 4) {
            return new Grid(0, 0, CELL, new double[0], new double[0], new int[0], 0, 0);
        }
        double[] energy = crossEnergy(view, columns, rows);
        double[] sorted = energy.clone();
        Arrays.sort(sorted);
        return new Grid(columns, rows, CELL * factor, energy, sorted, new int[energy.length],
                sorted[sorted.length / 2], sorted[sorted.length / 4]);
    }

    /** Flood fill consumes its input. Use the sorting scratch space for the first pass. */
    private record Grid(int columns, int rows, int cell, double[] energy, double[] scratch, int[] stack,
                        double median, double lowerQuartile) {
        List<Box> small(boolean sheet) {
            // Dense print can set the median well above the contrast of a faint symbol.
            return isolatedBoxes(sheet ? 2 * lowerQuartile : SMALL_MEDIAN * median, sheet ? Shape.SHEET : Shape.SMALL);
        }

        List<Box> isolatedBoxes(double threshold, Shape shape) {
            double least = Math.max(FAINT_LEAST, threshold);
            System.arraycopy(energy, 0, scratch, 0, energy.length);
            List<Box> small = gather(scratch, least, shape);
            small.removeIf(box -> !isolated(box, energy, columns, rows, cell, least));
            return small;
        }

        List<Box> normal() {
            return gather(energy, Math.max(LEAST, OVER_MEDIAN * median), Shape.NORMAL);
        }

        private List<Box> gather(double[] values, double least, Shape shape) {
            List<Box> boxes = new ArrayList<>();
            for (int start = 0; start < values.length; start++) {
                if (values[start] >= least) {
                    Box box = patch(values, columns, rows, start, least, stack, cell, shape);
                    if (box != null) {
                        boxes.add(box);
                    }
                }
            }
            boxes.sort((a, b) -> Double.compare(b.weight, a.weight));
            return boxes;
        }
    }

    /** Require a quiet perimeter two cells out, except where the page edge cuts it off. */
    private static boolean isolated(Box box, double[] energy, int columns, int rows, int cell, double least) {
        if (Math.max(box.x1 - box.x0, box.y1 - box.y0) > SMALL_SIDE) {
            return false;
        }
        int x0 = box.x0 / cell - 2;
        int y0 = box.y0 / cell - 2;
        int x1 = box.x1 / cell + 1;
        int y1 = box.y1 / cell + 1;
        for (int y = Math.max(0, y0); y <= Math.min(rows - 1, y1); y++) {
            for (int x = Math.max(0, x0); x <= Math.min(columns - 1, x1); x++) {
                if ((x == x0 || x == x1 || y == y0 || y == y1) && energy[y * columns + x] >= least) {
                    return false;
                }
            }
        }
        return true;
    }

    /** For each cell the smaller eigenvalue of the structure tensor of the cells around it, per pixel. */
    private static double[] crossEnergy(GrayU8 view, int columns, int rows) {
        int[] xx = new int[columns * rows];
        int[] yy = new int[columns * rows];
        int[] xy = new int[columns * rows];
        byte[] data = view.data;
        int stride = view.stride;
        for (int y = 1; y < Math.min(view.height - 1, rows * CELL); y++) {
            int row = view.startIndex + y * stride;
            int cells = y / CELL * columns;
            for (int column = 0; column < columns; column++) {
                int from = row + Math.max(1, column * CELL);
                int to = row + Math.min(view.width - 1, (column + 1) * CELL);
                int sumXx = 0;
                int sumYy = 0;
                int sumXy = 0;
                for (int at = from; at < to; at++) {
                    int dx = (data[at + 1] & 255) - (data[at - 1] & 255);
                    int dy = (data[at + stride] & 255) - (data[at - stride] & 255);
                    sumXx += dx * dx;
                    sumYy += dy * dy;
                    sumXy += dx * dy;
                }
                xx[cells + column] += sumXx;
                yy[cells + column] += sumYy;
                xy[cells + column] += sumXy;
            }
        }
        double[] energy = new double[columns * rows];
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < columns; x++) {
                double a = 0;
                double b = 0;
                double c = 0;
                int count = 0;
                for (int j = Math.max(0, y - 1); j <= Math.min(rows - 1, y + 1); j++) {
                    for (int i = Math.max(0, x - 1); i <= Math.min(columns - 1, x + 1); i++) {
                        int cell = j * columns + i;
                        a += xx[cell];
                        b += yy[cell];
                        c += xy[cell];
                        count++;
                    }
                }
                energy[y * columns + x] = (a + b - Math.sqrt((a - b) * (a - b) + 4 * c * c)) / (2.0 * count * CELL * CELL);
            }
        }
        return energy;
    }

    /** The patch of the cells of at least {@code least} that touch {@code start}, set to zero; null when it is not shaped like a symbol. */
    private static Box patch(double[] energy, int columns, int rows, int start, double least, int[] stack, int cell, Shape shape) {
        int top = 0;
        stack[top++] = start;
        double sum = energy[start];
        energy[start] = 0;
        int count = 0;
        int x0 = columns;
        int y0 = rows;
        int x1 = 0;
        int y1 = 0;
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
            x0 = Math.min(x0, x);
            x1 = Math.max(x1, x);
            y0 = Math.min(y0, y);
            y1 = Math.max(y1, y);
            sx += x;
            sy += y;
            sxx += x * x;
            syy += y * y;
            sxy += x * y;
            for (int side = 0; side < 4; side++) {
                int i = x + (side == 0 ? 1 : side == 1 ? -1 : 0);
                int j = y + (side == 2 ? 1 : side == 3 ? -1 : 0);
                if (i >= 0 && j >= 0 && i < columns && j < rows && energy[j * columns + i] >= least) {
                    sum += energy[j * columns + i];
                    energy[j * columns + i] = 0;
                    stack[top++] = j * columns + i;
                }
            }
        }
        if (count < shape.cells || sum < shape.mean * least * count) {
            return null;
        }
        // The variances of a filled rectangle are its sides squared over 12, a cell's own a twelfth.
        double mx = sx / count;
        double my = sy / count;
        double a = sxx / count - mx * mx + 1 / 12.0;
        double b = syy / count - my * my + 1 / 12.0;
        double c = sxy / count - mx * my;
        double spread = Math.sqrt((a - b) * (a - b) + 4 * c * c);
        double major = (a + b + spread) / 2;
        double minor = (a + b - spread) / 2;
        if (major > shape.longest * shape.longest * minor || count < shape.compact * 12 * Math.sqrt(major * minor)) {
            return null;
        }
        return new Box(x0 * cell, y0 * cell, (x1 + 1) * cell, (y1 + 1) * cell, sum / least);
    }
}
