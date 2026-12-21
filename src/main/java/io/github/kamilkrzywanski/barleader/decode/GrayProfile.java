/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The gray profile across the bars of a strip, in quarter pixels, that {@link Code128Fit} and
 * {@link EanFit} fit their patterns to: rows averaged after undoing the shear of tilted bars, the
 * stretches between quiet zones, and the normal distribution function that blurs a module edge.
 */
final class GrayProfile {
    /** Profile samples per pixel. */
    static final int FINE = 4;
    static final double STEP = 1.0 / FINE;
    /** A quiet zone of a span is at least this many pixels of flat, light profile. */
    private static final double QUIET = 8;
    private static final double MARGIN = 6;
    static final double MIN_SPAN = 40;
    private static final double MAX_SPAN = 1200;
    private static final double[] PHI = phiTable();

    private GrayProfile() {
    }

    /** Horizontal shift of the bars per row, from the profiles {@code distance} rows above and below. */
    static double shear(GrayU8 strip, int y, int distance, int half) {
        int above = y - distance;
        int below = y + distance;
        if (above - half < 0 || below + half >= strip.height) {
            return 0;
        }
        double[] a = profile(strip, above, half, 0);
        double[] b = profile(strip, below, half, 0);
        int reach = (int) Math.ceil(Math.min(2 * distance * 0.07, 12) * FINE);
        double[] score = new double[2 * reach + 1];
        int bestShift = 0;
        for (int shift = -reach; shift <= reach; shift++) {
            int from = Math.max(0, -shift);
            int to = Math.min(a.length, b.length - shift);
            if (to - from < 2) {
                return 0;
            }
            double meanA = 0;
            double meanB = 0;
            for (int i = from; i < to; i++) {
                meanA += a[i];
                meanB += b[i + shift];
            }
            meanA /= to - from;
            meanB /= to - from;
            double covariance = 0;
            for (int i = from; i < to; i++) {
                covariance += (a[i] - meanA) * (b[i + shift] - meanB);
            }
            score[shift + reach] = covariance / (to - from);
            if (score[shift + reach] > score[bestShift + reach]) {
                bestShift = shift;
            }
        }
        double fraction = 0;
        int at = bestShift + reach;
        if (at > 0 && at < score.length - 1) {
            double curvature = score[at - 1] - 2 * score[at] + score[at + 1];
            if (curvature < 0) {
                fraction = 0.5 * (score[at - 1] - score[at + 1]) / curvature;
            }
        }
        return (bestShift + fraction) * STEP / (below - above);
    }

    /** The mean of rows {@code y - half} to {@code y + half}, each shifted by its distance times {@code slope}. */
    static double[] profile(GrayU8 strip, int y, int half, double slope) {
        int count = (strip.width - 1) * FINE;
        double[] out = new double[count];
        int top = Math.max(0, y - half);
        int bottom = Math.min(strip.height - 1, y + half);
        for (int i = 0; i < count; i++) {
            double x = i * STEP;
            double sum = 0;
            int rows = 0;
            for (int row = top; row <= bottom; row++) {
                double shifted = x + (row - y) * slope;
                int x0 = (int) Math.floor(shifted);
                if (x0 < 0 || x0 + 1 >= strip.width) {
                    continue;
                }
                double fraction = shifted - x0;
                sum += strip.get(x0, row) * (1 - fraction) + strip.get(x0 + 1, row) * fraction;
                rows++;
            }
            out[i] = rows > 0 ? sum / rows : i > 0 ? out[i - 1] : 255;
        }
        return out;
    }

    /** Stretches between quiet zones, as sample ranges with some quiet zone on each side. */
    static List<int[]> spans(double[] g) {
        int n = g.length;
        double low = Double.MAX_VALUE;
        double high = -1;
        for (double v : g) {
            low = Math.min(low, v);
            high = Math.max(high, v);
        }
        double contrast = high - low;
        List<int[]> spans = new ArrayList<>();
        if (contrast < 20) {
            return spans;
        }
        int window = (int) (QUIET * FINE);
        boolean[] quiet = new boolean[n];
        for (int i = 0; i + window <= n; i++) {
            double min = Double.MAX_VALUE;
            double max = -1;
            for (int j = i; j < i + window; j++) {
                min = Math.min(min, g[j]);
                max = Math.max(max, g[j]);
            }
            if (max - min < 0.25 * contrast && min > low + 0.5 * contrast) {
                Arrays.fill(quiet, i, i + window, true);
            }
        }
        int margin = (int) (MARGIN * FINE);
        int i = 0;
        while (i < n && !quiet[i]) {
            i++;
        }
        while (i < n) {
            while (i < n && quiet[i]) {
                i++;
            }
            int start = i;
            while (i < n && !quiet[i]) {
                i++;
            }
            if (i >= n) {
                break;
            }
            double width = (i - start) * STEP;
            if (width >= MIN_SPAN && width <= MAX_SPAN) {
                spans.add(new int[]{Math.max(0, start - margin), Math.min(n, i + margin)});
            }
        }
        return spans;
    }

    /**
     * Where the profile of a span first falls {@code share} of the way from the quiet zone at its start to
     * its darkest sample, and last from the one at its end, in pixels; null when it does not.
     */
    static double[] edges(double[] g, double share) {
        int n = g.length;
        double dark = Double.MAX_VALUE;
        for (double v : g) {
            dark = Math.min(dark, v);
        }
        int quiet = Math.min(16, Math.max(4, n / 40));
        double whiteLeft = 0;
        double whiteRight = 0;
        for (int i = 0; i < quiet; i++) {
            whiteLeft += g[i] / quiet;
            whiteRight += g[n - 1 - i] / quiet;
        }
        double thresholdLeft = whiteLeft + (dark - whiteLeft) * share;
        double thresholdRight = whiteRight + (dark - whiteRight) * share;
        double left = -1;
        for (int i = 1; i < n && left < 0; i++) {
            if (g[i] < thresholdLeft && g[i - 1] >= thresholdLeft) {
                left = (i - 1 + (g[i - 1] - thresholdLeft) / (g[i - 1] - g[i])) * STEP;
            }
        }
        double right = -1;
        for (int i = n - 2; i >= 0 && right < 0; i--) {
            if (g[i] < thresholdRight && g[i + 1] >= thresholdRight) {
                right = (i + 1 - (g[i + 1] - thresholdRight) / (g[i + 1] - g[i])) * STEP;
            }
        }
        return left < 0 || right <= left ? null : new double[]{left, right};
    }

    /** How many bars {@code g} shows: the times it falls and rises again by {@code share} of its contrast. */
    static int bars(double[] g, double share) {
        double low = Double.MAX_VALUE;
        double high = -1;
        for (double v : g) {
            low = Math.min(low, v);
            high = Math.max(high, v);
        }
        double least = (high - low) * share;
        int bars = 0;
        boolean falling = false;
        double turn = g[0];
        for (double v : g) {
            if (falling) {
                turn = Math.min(turn, v);
                if (v > turn + least) {
                    bars++;
                    falling = false;
                    turn = v;
                }
            } else {
                turn = Math.max(turn, v);
                if (v < turn - least) {
                    falling = true;
                    turn = v;
                }
            }
        }
        return bars;
    }

    /** The profile reversed, for reading a symbol upside down. */
    static double[] reversed(double[] forward) {
        double[] backward = new double[forward.length];
        for (int i = 0; i < forward.length; i++) {
            backward[i] = forward[forward.length - 1 - i];
        }
        return backward;
    }

    /** The normal distribution function from -6 to 6 in steps of 0.01. */
    private static double[] phiTable() {
        double[] table = new double[1201];
        for (int i = 0; i < table.length; i++) {
            double z = (i - 600) / 100.0;
            double t = 1 / (1 + 0.2316419 * Math.abs(z));
            double density = 0.3989423 * Math.exp(-z * z / 2);
            double tail = density * t * (0.3193815 + t * (-0.3565638 + t * (1.781478 + t * (-1.821256 + t * 1.330274))));
            table[i] = z > 0 ? 1 - tail : tail;
        }
        return table;
    }

    /**
     * The dot products of every pair of the rows of {@code blurred} into {@code overlap}, the same
     * sums as over the whole rows: a row is a difference of two {@link #phi}, which is exactly 0 or
     * 1 six sigma from an edge, so it is exactly 0 outside a stretch around its module, and only
     * where two such stretches meet is a product other than 0.
     */
    static void overlaps(double[][] blurred, double[][] overlap) {
        int rows = blurred.length;
        overlaps(blurred, overlap, rows, blurred[0].length, new int[rows], new int[rows]);
    }

    /** As above, restricted to the active rectangle of a reusable window. */
    static void overlaps(double[][] blurred, double[][] overlap, int rows, int count, int[] from, int[] to) {
        for (int j = 0; j < rows; j++) {
            double[] row = blurred[j];
            int lo = 0;
            while (lo < count && row[lo] == 0) {
                lo++;
            }
            int hi = count - 1;
            while (hi >= lo && row[hi] == 0) {
                hi--;
            }
            from[j] = lo;
            to[j] = hi;
        }
        for (int a = 0; a < rows; a++) {
            for (int b = a; b < rows; b++) {
                double dot = 0;
                int end = Math.min(to[a], to[b]);
                double[] ra = blurred[a];
                double[] rb = blurred[b];
                for (int i = Math.max(from[a], from[b]); i <= end; i++) {
                    dot += ra[i] * rb[i];
                }
                overlap[a][b] = dot;
                overlap[b][a] = dot;
            }
        }
    }

    static double phi(double z) {
        double at = z * 100 + 600;
        if (at <= 0) {
            return 0;
        }
        if (at >= 1200) {
            return 1;
        }
        int i = (int) at;
        return PHI[i] + (PHI[i + 1] - PHI[i]) * (at - i);
    }
}
