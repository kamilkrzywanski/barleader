/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import static io.github.kamilkrzywanski.barleader.locate.dm.GridPattern.QUIET;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.P;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Warp;

import java.util.ArrayList;
import java.util.List;

/**
 * How far the modules of a symbol lie off its homography, as paper curls and crumples: at nodes about
 * {@link #PITCH} modules apart, and between them in proportion. Each node, those near an anchor of its {@link GridPattern} first,
 * goes where the middles of the modules around it are the darkest and lightest, and those known as dark or
 * light are so, while neighbours in a row keep near a straight line. Unlike the bent grid of
 * {@link QrDetector}, which follows the edges of a black matrix, it needs no edge to be sharp.
 */
final class GridMesh {
    private static final double PITCH = 6;
    /** What a bend of one module between neighbours costs, in modules turned from gray to dark or light. */
    private static final double STIFFNESS = 0.1;
    /** A module counts no more than this many times the contrast around it. */
    private static final double MOST = 1.5;
    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    private final GrayU8 gray;
    private final GridPattern pattern;
    private final Warp warp;
    private final GridUnblur.Darkness light;
    private final int columns;
    private final int rows;
    private final double pitchX;
    private final double pitchY;
    /** The way across and down of each node, in modules, as row and column. */
    private final double[][] across;
    private final double[][] down;

    /** {@code light} is the darkness of the modules under {@code warp} alone, for the light around each. */
    GridMesh(GrayU8 gray, GridPattern pattern, Warp warp, GridUnblur.Darkness light) {
        this.gray = gray;
        this.pattern = pattern;
        this.warp = warp;
        this.light = light;
        columns = Math.max(4, (int) Math.round(pattern.width / PITCH) + 1);
        rows = Math.max(4, (int) Math.round(pattern.height / PITCH) + 1);
        pitchX = pattern.width / (double) (columns - 1);
        pitchY = pattern.height / (double) (rows - 1);
        across = new double[rows][columns];
        down = new double[rows][columns];
        bend();
    }

    /** Where module position {@code u}, {@code v} is in the image. */
    P apply(double u, double v) {
        return warp.apply(u + at(across, u, v), v + at(down, u, v));
    }

    private void bend() {
        List<int[]> order = new ArrayList<>(columns * rows);
        for (int j = 0; j < rows; j++) {
            for (int i = 0; i < columns; i++) {
                order.add(new int[]{i, j});
            }
        }
        order.sort((a, b) -> Double.compare(fromAnchor(a), fromAnchor(b)));
        boolean[][] placed = new boolean[rows][columns];
        for (int[] node : order) {
            extend(node[0], node[1], placed);
            move(node[0], node[1], 0.4, 0.1);
            placed[node[1]][node[0]] = true;
        }
        for (int round = 0; round < 3; round++) {
            for (int[] node : order) {
                move(node[0], node[1], 0.2, 0.05);
            }
        }
    }

    private double fromAnchor(int[] node) {
        double near = Double.MAX_VALUE;
        for (double[] anchor : pattern.anchors) {
            near = Math.min(near, Math.hypot(node[0] * pitchX - anchor[0], node[1] * pitchY - anchor[1]));
        }
        return near;
    }

    /** Puts a node where the lines through the neighbours already {@code placed} lead. */
    private void extend(int i, int j, boolean[][] placed) {
        double u = 0;
        double v = 0;
        int count = 0;
        for (int[] side : SIDES) {
            int i1 = i + side[0];
            int j1 = j + side[1];
            if (!in(i1, j1) || !placed[j1][i1]) {
                continue;
            }
            int i2 = i1 + side[0];
            int j2 = j1 + side[1];
            boolean line = in(i2, j2) && placed[j2][i2];
            u += line ? 2 * across[j1][i1] - across[j2][i2] : across[j1][i1];
            v += line ? 2 * down[j1][i1] - down[j2][i2] : down[j1][i1];
            count++;
        }
        if (count > 0) {
            across[j][i] = u / count;
            down[j][i] = v / count;
        }
    }

    private boolean in(int i, int j) {
        return i >= 0 && j >= 0 && i < columns && j < rows;
    }

    private void move(int i, int j, double from, double to) {
        double best = worth(i, j);
        for (double step = from; step >= to; step /= 2) {
            boolean moved = true;
            for (int round = 0; moved && round < 4; round++) {
                moved = false;
                for (int[] side : SIDES) {
                    double u = across[j][i];
                    double v = down[j][i];
                    across[j][i] += side[0] * step;
                    down[j][i] += side[1] * step;
                    double here = worth(i, j);
                    if (here > best + 1e-9) {
                        best = here;
                        moved = true;
                    } else {
                        across[j][i] = u;
                        down[j][i] = v;
                    }
                }
            }
        }
    }

    /** How dark and light the modules are that node {@code i}, {@code j} moves, less what it bends. */
    private double worth(int i, int j) {
        int x0 = Math.max(0, (int) Math.ceil((i - 1) * pitchX - 0.5));
        int x1 = Math.min(pattern.width - 1, (int) ((i + 1) * pitchX - 0.5));
        int y0 = Math.max(0, (int) Math.ceil((j - 1) * pitchY - 0.5));
        int y1 = Math.min(pattern.height - 1, (int) ((j + 1) * pitchY - 0.5));
        double sum = 0;
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                P at = apply(x + 0.5, y + 0.5);
                double dark = light.of(GridPattern.gray(gray, at.x, at.y), x + QUIET, y + QUIET);
                int known = pattern.known[y + QUIET][x + QUIET];
                sum += Math.max(-MOST, Math.min(MOST, known == 0 ? Math.abs(dark) : known * dark));
            }
        }
        return sum - STIFFNESS * pitchX * pitchY * (bends(across, i, j) + bends(down, i, j));
    }

    /** The squares of the bends in row and column that node {@code i}, {@code j} is part of. */
    private double bends(double[][] way, int i, int j) {
        double sum = 0;
        for (int k = -1; k <= 1; k++) {
            if (in(i + k - 1, j) && in(i + k + 1, j)) {
                double bend = way[j][i + k - 1] - 2 * way[j][i + k] + way[j][i + k + 1];
                sum += bend * bend;
            }
            if (in(i, j + k - 1) && in(i, j + k + 1)) {
                double bend = way[j + k - 1][i] - 2 * way[j + k][i] + way[j + k + 1][i];
                sum += bend * bend;
            }
        }
        return sum;
    }

    private double at(double[][] way, double u, double v) {
        double i = Math.max(0, Math.min(columns - 1.001, u / pitchX));
        double j = Math.max(0, Math.min(rows - 1.001, v / pitchY));
        int x = (int) i;
        int y = (int) j;
        double fx = i - x;
        double fy = j - y;
        return (way[y][x] * (1 - fx) + way[y][x + 1] * fx) * (1 - fy) + (way[y + 1][x] * (1 - fx) + way[y + 1][x + 1] * fx) * fy;
    }
}
