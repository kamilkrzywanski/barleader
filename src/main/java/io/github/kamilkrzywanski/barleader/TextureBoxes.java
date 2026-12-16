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
 * A rectangular Data Matrix is too long for one: shapes as long as it let in the words of any text.
 */
final class TextureBoxes {
    /** About the shorter side of the reduced frame, in pixels. */
    private static final int SIDE = 700;
    private static final int CELL = 8;
    /** How far above the median cell of the frame a cell has to be. */
    private static final double OVER_MEDIAN = 2.5;
    /** The least energy of a cell, per pixel: the noise of a flat frame stays below it. */
    private static final double LEAST = 20;
    /** The least cells of a patch; the three by three cells make even a small symbol this large. */
    private static final int LEAST_CELLS = 12;
    /** The most a patch may be longer than wide. */
    private static final double LONGEST = 1.25;
    /** The least share of the rectangle of its moments a patch has to fill. */
    private static final double COMPACT = 0.92;
    /** How far above the threshold of a cell the mean of a patch has to be. */
    private static final double LEAST_MEAN = 1.1;

    private TextureBoxes() {
    }

    /** A patch: its bounds in the frame and its weight, the energy of its cells over the threshold. */
    record Box(int x0, int y0, int x1, int y1, double weight) {
    }

    /** The patches of {@code gray}, the heaviest first. */
    static List<Box> find(GrayU8 gray) {
        int factor = Math.max(1, Math.min(gray.width, gray.height) / SIDE);
        GrayU8 view = factor == 1 ? gray : Geometry.boxDownscaled(gray, factor).image();
        int columns = view.width / CELL;
        int rows = view.height / CELL;
        if (columns < 4 || rows < 4) {
            return List.of();
        }
        double[] energy = crossEnergy(view, columns, rows);
        double[] sorted = energy.clone();
        Arrays.sort(sorted);
        double least = Math.max(LEAST, OVER_MEDIAN * sorted[sorted.length / 2]);
        List<Box> boxes = new ArrayList<>();
        int[] stack = new int[columns * rows];
        for (int start = 0; start < energy.length; start++) {
            if (energy[start] >= least) {
                Box box = patch(energy, columns, rows, start, least, stack, CELL * factor);
                if (box != null) {
                    boxes.add(box);
                }
            }
        }
        boxes.sort((a, b) -> Double.compare(b.weight, a.weight));
        return boxes;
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
    private static Box patch(double[] energy, int columns, int rows, int start, double least, int[] stack, int cell) {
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
        if (count < LEAST_CELLS || sum < LEAST_MEAN * least * count) {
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
        if (major > LONGEST * LONGEST * minor || count < COMPACT * 12 * Math.sqrt(major * minor)) {
            return null;
        }
        return new Box(x0 * cell, y0 * cell, (x1 + 1) * cell, (y1 + 1) * cell, sum / least);
    }
}
