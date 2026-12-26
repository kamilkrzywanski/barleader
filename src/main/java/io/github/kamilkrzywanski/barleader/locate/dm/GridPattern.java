/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.P;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Warp;

import java.util.List;

/**
 * The modules every symbol of one kind and size has alike, such as finder, timing and alignment patterns, and the
 * quiet zone. {@link #agreement} tells how well the gray under a grid shows them, pattern by pattern, so a shadow or
 * a glare over a part of the symbol does not count.
 */
final class GridPattern {
    /** Modules of the quiet zone kept around the symbol. */
    static final int QUIET = 2;
    /** The variance of the gray below which a pattern counts as not seen. */
    static final double FLAT = 4;

    final int width;
    final int height;
    /** 1 dark, -1 light and 0 for a module that differs from symbol to symbol, as row and column, {@link #QUIET} more on each side. */
    final int[][] known;
    /** Where the grid is sure from the start, as module positions: a bend grows from there. */
    final double[][] anchors;
    /** The patterns, each as the x and y of its modules and their darkness after a small blur, with mean 0 and square sum 1. */
    private final float[][] groups;
    /** How many of the groups, the first, fix the corners of the symbol. */
    private final int outer;

    /** {@code boxes} are the patterns, each as left, top, right and bottom, the last two past the end, the first {@code outer} those that fix the corners. */
    GridPattern(int width, int height, int[][] known, List<int[]> boxes, int outer, double[][] anchors) {
        this.width = width;
        this.height = height;
        this.known = known;
        this.anchors = anchors;
        this.outer = outer;
        groups = new float[boxes.size()][];
        for (int i = 0; i < groups.length; i++) {
            groups[i] = group(boxes.get(i));
        }
    }

    /** The modules of a symbol of which nothing is known but the light around it. */
    static int[][] unknown(int width, int height) {
        int[][] known = new int[height + 2 * QUIET][width + 2 * QUIET];
        for (int y = 0; y < known.length; y++) {
            for (int x = 0; x < known[y].length; x++) {
                boolean inside = x >= QUIET && y >= QUIET && x < width + QUIET && y < height + QUIET;
                known[y][x] = inside ? 0 : -1;
            }
        }
        return known;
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

    /** {@code values} moved and scaled to mean 0 and square sum 1. */
    static void unit(double[] values) {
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

    /** The gray at {@code x}, {@code y} between the middles of the pixels around; past the edge that of the edge. */
    static double gray(GrayU8 gray, double x, double y) {
        double px = clamp(x - 0.5, gray.width - 1.001);
        double py = clamp(y - 0.5, gray.height - 1.001);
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

    private static double clamp(double value, double limit) {
        double capped = value > limit ? limit : value;
        return capped <= 0 ? 0 : capped;
    }
}
