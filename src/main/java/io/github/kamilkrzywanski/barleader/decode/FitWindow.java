/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import static io.github.kamilkrzywanski.barleader.decode.GrayProfile.STEP;

/**
 * Least-squares fit of dark modules to a gray profile. One search owns this window
 * and scores each set of patterns before moving it. Nothing is shared across bands,
 * directions or calls to the reader.
 */
final class FitWindow {
    // At most the 13 modules of the Code 128 stop and the first bar after it.
    private static final int MAX_ROWS = 14;
    private final double[] profile;
    private final double[] response = new double[MAX_ROWS];
    private final double[] product = new double[MAX_ROWS];
    private final double[][] overlap = new double[MAX_ROWS][MAX_ROWS];
    private final int[] from = new int[MAX_ROWS];
    private final int[] to = new int[MAX_ROWS];
    private double[] edge;
    private double[][] blurred;
    private int rows;
    private int count;
    private double sum;
    private double squares;

    FitWindow(double[] profile) {
        this.profile = profile;
    }

    /** Include the next bar, sampling from half a module before the symbol to its end. */
    boolean code128(double x, double width, double sigma, int modules) {
        return move(x, width, sigma, 0, modules + 1, x + modules * width);
    }

    /** Include both neighbours and sample half a module on each side. */
    boolean ean(double x, double width, double sigma, int modules) {
        return move(x, width, sigma, -1, modules + 2, x + (modules + 0.5) * width);
    }

    /** Only the first rows by count entries are live after a successful move. */
    private boolean move(double x, double width, double sigma, int offset, int rows, double end) {
        int first = (int) Math.ceil((x - 0.5 * width) / STEP);
        int last = (int) Math.floor(end / STEP);
        if (first < 0 || last >= profile.length || last <= first) {
            return false;
        }
        count = last - first + 1;
        this.rows = rows;
        if (edge == null || edge.length < count) {
            int capacity = Integer.highestOneBit(count - 1) * 2;
            edge = new double[capacity];
            blurred = new double[MAX_ROWS][capacity];
        }
        sum = 0;
        squares = 0;
        double start = x + offset * width;
        for (int i = 0; i < count; i++) {
            double value = profile[first + i];
            sum += value;
            squares += value * value;
            edge[i] = GrayProfile.phi((start - (first + i) * STEP) / sigma);
        }
        // Each blurred module is the difference of adjacent edges. Keep just the
        // previous edge and preserve the order of the floating-point sums.
        for (int j = 0; j < rows; j++) {
            double at = x + (j + offset + 1) * width;
            double[] row = blurred[j];
            double total = 0;
            double weighted = 0;
            for (int i = 0; i < count; i++) {
                double next = GrayProfile.phi((at - (first + i) * STEP) / sigma);
                double value = next - edge[i];
                edge[i] = next;
                row[i] = value;
                total += value;
                weighted += value * profile[first + i];
            }
            response[j] = total;
            product[j] = weighted;
        }
        GrayProfile.overlaps(blurred, overlap, rows, count, from, to);
        return true;
    }

    /** Residual of the best fit with dark bars, over the variance of the window. */
    double cost(boolean[] dark) {
        double model = 0;
        double modelTimesProfile = 0;
        double modelSquares = 0;
        for (int a = 0; a < rows; a++) {
            if (!dark[a]) {
                continue;
            }
            model += response[a];
            modelTimesProfile += product[a];
            for (int b = 0; b < rows; b++) {
                if (dark[b]) {
                    modelSquares += overlap[a][b];
                }
            }
        }
        double determinant = count * modelSquares - model * model;
        double variance = squares - sum * sum / count;
        if (Math.abs(determinant) < 1e-9 || variance < 1e-6) {
            return Double.POSITIVE_INFINITY;
        }
        // Bars are darker than spaces by at least one gray level.
        double slope = Math.min(-1, (count * modelTimesProfile - model * sum) / determinant);
        double white = (sum - slope * model) / count;
        double residual = squares + count * white * white + slope * slope * modelSquares
                - 2 * white * sum - 2 * slope * modelTimesProfile + 2 * white * slope * model;
        return Math.max(residual, 0) / variance;
    }
}
