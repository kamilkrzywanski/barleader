/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.util.Arrays;

/**
 * Code 128 with modules of about one pixel, read by fitting the gray profile of a strip whose
 * bars are about vertical. A one-module bar under a pixel and a half never crosses a threshold
 * cleanly, but the profile it leaves still matches its pattern blurred. Every symbol position
 * gets the least-squares residual of every pattern under a Gaussian blur, and a search over the
 * weighted sum modulo 103 finds the cheapest sequence whose check symbol is right.
 *
 * <p>The outer edges of the symbol come from the profile, the number of symbols, the blur and a
 * quarter pixel at each end from how well the start and stop patterns fit; only the best of
 * those get the full fit; when none counts, the best few again with each symbol shifted to where
 * it fits best. A read is kept when the check did not have to change any symbol, the
 * mean residual is small, and every symbol fits clearly better than its runner-up. On BarBeR's
 * ParcelBar part that reads 50 parcel codes in fast mode that no threshold reads, mostly with
 * modules of 0.7 to 1.3 pixels, and one wrong text; on KAIST's photos without a barcode it
 * reads nothing.
 */
public final class Code128Fit {
    private static final double STEP = GrayProfile.STEP;
    private static final double MIN_SPAN = GrayProfile.MIN_SPAN;
    private static final double MIN_MODULE = 0.6;
    private static final double MAX_MODULE = 3.5;
    private static final double[] SIGMAS = {0.7, 0.9, 1.1};
    private static final double[] SHIFTS = {-0.25, 0, 0.25};
    /** Screened geometries that get the full fit. */
    private static final int KEEP = 16;
    /** The best screened geometries that are aligned symbol by symbol when no fit counts. */
    private static final int ALIGN = 4;
    /** Shifts of one symbol from where a constant module puts it, in modules. */
    private static final double[] OFFSETS = {-0.75, -0.5, -0.25, 0, 0.25, 0.5, 0.75};
    /**
     * The best screened geometry above this gets no full fit. Accepted fits on the snapshot images
     * stayed under 0.96, and a fit that does not count costs far more than the screen.
     */
    private static final double MAX_SCREEN = 1.1;
    private static final double MAX_COST = 0.2;
    private static final double MIN_MARGIN = 0.05;
    private static final int STOP = 106;
    private static final int[] STOP_PATTERN = {2, 3, 3, 1, 1, 1, 2};
    /** Dark modules of each pattern, then the first bar of the next symbol. */
    private static final boolean[][] DARK = darkModules();

    private Code128Fit() {
    }

    /** {@code left} and {@code right} are the outer edges in strip pixels on row {@code y}. */
    public record Found(String text, double left, double right, double y, boolean upsideDown, String identifier) {
    }

    public static Found read(GrayU8 strip) {
        return strip == null ? null : read(new StripBands(strip));
    }

    /** {@link #read(GrayU8)} on bands {@link EanFit} may already have sampled. */
    public static Found read(StripBands bands) {
        GrayU8 strip = bands.strip;
        if (strip == null || strip.width < MIN_SPAN || strip.height < 6) {
            return null;
        }
        for (int band = 0; band < StripBands.count(); band++) {
            StripBands.Band b = bands.band(band);
            for (int[] span : b.spans()) {
                Found found = readSpan(b.profile(), span[0], span[1], b.y());
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * {@link #read(StripBands)} with the bands, and both directions of each of their spans, fitted
     * side by side by {@code runAll}, or one after another when it is null: the first fit that
     * counts in the order of one after another.
     */
    public static Found read(StripBands bands, java.util.function.Consumer<java.util.List<Runnable>> runAll) {
        if (runAll == null) {
            return read(bands);
        }
        GrayU8 strip = bands.strip;
        if (strip == null || strip.width < MIN_SPAN || strip.height < 6) {
            return null;
        }
        for (StripBands.Searched<Fit> span : StripBands.searched(bands.bands(0, StripBands.count(), runAll), Code128Fit::search, runAll)) {
            Found found = found(span.ahead, span.behind, span.span[0], span.forward.length, span.band.y());
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static Found readSpan(double[] profile, int from, int to, int y) {
        double[] forward = Arrays.copyOfRange(profile, from, to);
        double[] backward = GrayProfile.reversed(forward);
        Fit ahead = search(forward);
        Fit behind = search(backward);
        return found(ahead, behind, from, forward.length, y);
    }

    /** The cheaper direction's fit of a span from sample {@code from}, {@code samples} long, when it is accepted. */
    private static Found found(Fit ahead, Fit behind, int from, int samples, int y) {
        boolean upsideDown = behind != null && (ahead == null || better(behind, ahead));
        Fit best = upsideDown ? behind : ahead;
        if (best == null || !best.accepted()) {
            return null;
        }
        double base = from * STEP;
        double length = (samples - 1) * STEP;
        double left = upsideDown ? base + length - best.right : base + best.left;
        double right = upsideDown ? base + length - best.left : base + best.right;
        return new Found(best.text, left, right, y, upsideDown, best.identifier);
    }

    /** One full fit: the symbol values, the mean residual, and how clear the worst symbol was. */
    private record Fit(String text, String identifier, double cost, double margin, boolean checkChanged, double left, double right) {
        boolean accepted() {
            return !checkChanged && cost < MAX_COST && margin >= MIN_MARGIN;
        }
    }

    /** An accepted fit beats one that is not; then the lower cost wins. */
    private static boolean better(Fit fit, Fit than) {
        if (fit.accepted() != than.accepted()) {
            return fit.accepted();
        }
        return fit.cost < than.cost;
    }

    /**
     * The cheapest full fit of the screened geometries, reading left to right. When none counts,
     * the best few are fitted again with each symbol shifted to where it fits best, as a module
     * a hundredth off or a slight perspective moves the last symbols of a long code by a module.
     */
    private static Fit search(double[] g) {
        int n = g.length;
        double dark = Double.MAX_VALUE;
        for (double v : g) {
            dark = Math.min(dark, v);
        }
        int quiet = Math.min(16, Math.max(4, n / 40));
        double whiteLeft = 0;
        double whiteRight = 0;
        for (int i = 0; i < quiet; i++) {
            whiteLeft += g[i];
            whiteRight += g[n - 1 - i];
        }
        double thresholdLeft = (whiteLeft / quiet + dark) / 2;
        double thresholdRight = (whiteRight / quiet + dark) / 2;
        double left = -1;
        for (int i = 1; i < n; i++) {
            if (g[i] < thresholdLeft) {
                left = (i - 1 + (g[i - 1] - thresholdLeft) / (g[i - 1] - g[i])) * STEP;
                break;
            }
        }
        double right = -1;
        for (int i = n - 2; i >= 0; i--) {
            if (g[i] < thresholdRight) {
                right = (i + 1 - (g[i + 1] - thresholdRight) / (g[i + 1] - g[i])) * STEP;
                break;
            }
        }
        if (left < 0 || right <= left) {
            return null;
        }
        FitWindow window = new FitWindow(g);
        double[] scores = new double[KEEP];
        double[][] kept = new double[KEEP][];
        Arrays.fill(scores, Double.MAX_VALUE);
        for (int symbols = 4; ; symbols++) {
            double module = (right - left) / (11 * symbols + 2);
            if (module < MIN_MODULE) {
                break;
            }
            if (module > MAX_MODULE) {
                continue;
            }
            for (double sigma : SIGMAS) {
                for (double shiftLeft : SHIFTS) {
                    if (!window.code128(left + shiftLeft, module, sigma, 11)) {
                        continue;
                    }
                    double start = Math.min(window.cost(DARK[103]), Math.min(window.cost(DARK[104]), window.cost(DARK[105])));
                    for (double shiftRight : SHIFTS) {
                        double width = (right + shiftRight - left - shiftLeft) / (11 * symbols + 2);
                        if (!window.code128(left + shiftLeft + 11 * (symbols - 1) * width, width, sigma, 13)) {
                            continue;
                        }
                        double score = start + window.cost(DARK[STOP]);
                        if (!(score < scores[KEEP - 1])) {
                            continue;
                        }
                        int at = KEEP - 1;
                        while (at > 0 && scores[at - 1] > score) {
                            scores[at] = scores[at - 1];
                            kept[at] = kept[at - 1];
                            at--;
                        }
                        scores[at] = score;
                        kept[at] = new double[]{symbols, sigma, left + shiftLeft, right + shiftRight};
                    }
                }
            }
        }
        if (!(scores[0] <= MAX_SCREEN)) {
            return null;
        }
        Fit best = null;
        for (double[] geometry : kept) {
            if (geometry == null) {
                continue;
            }
            Fit fit = fit(window, geometry[2], geometry[3], (int) geometry[0], geometry[1], null);
            if (fit != null && (best == null || fit.cost < best.cost)) {
                best = fit;
            }
        }
        if (best != null && best.accepted()) {
            return best;
        }
        for (int i = 0; i < ALIGN && kept[i] != null; i++) {
            double[] geometry = kept[i];
            double[] shifts = align(window, geometry[2], geometry[3], (int) geometry[0], geometry[1]);
            Fit fit = shifts == null ? null : fit(window, geometry[2], geometry[3], (int) geometry[0], geometry[1], shifts);
            if (fit != null && (best == null || better(fit, best))) {
                best = fit;
            }
        }
        return best;
    }

    /**
     * Each symbol's shift from {@link #OFFSETS}, neighbours at most one step apart, that minimises
     * the sum of every symbol's cheapest pattern at its shift. Null when a window leaves the profile.
     */
    private static double[] align(FitWindow window, double left, double right, int symbols, double sigma) {
        double module = (right - left) / (11 * symbols + 2);
        int n = OFFSETS.length;
        double[][] total = new double[symbols][n];
        int[][] from = new int[symbols][n];
        for (int k = 0; k < symbols; k++) {
            boolean stop = k == symbols - 1;
            int low = stop ? STOP : k == 0 ? 103 : 0;
            int high = stop ? STOP : k == 0 ? 105 : 102;
            for (int o = 0; o < n; o++) {
                if (!window.code128(left + (11 * k + OFFSETS[o]) * module, module, sigma, stop ? 13 : 11)) {
                    return null;
                }
                double cheapest = Double.POSITIVE_INFINITY;
                for (int value = low; value <= high; value++) {
                    cheapest = Math.min(cheapest, window.cost(DARK[value]));
                }
                if (k == 0) {
                    total[k][o] = cheapest;
                    continue;
                }
                total[k][o] = Double.POSITIVE_INFINITY;
                for (int p = Math.max(0, o - 1); p <= Math.min(n - 1, o + 1); p++) {
                    if (total[k - 1][p] + cheapest < total[k][o]) {
                        total[k][o] = total[k - 1][p] + cheapest;
                        from[k][o] = p;
                    }
                }
            }
        }
        int o = 0;
        for (int i = 1; i < n; i++) {
            if (total[symbols - 1][i] < total[symbols - 1][o]) {
                o = i;
            }
        }
        double[] shifts = new double[symbols];
        for (int k = symbols - 1; k >= 0; k--) {
            shifts[k] = OFFSETS[o];
            o = from[k][o];
        }
        return shifts;
    }

    /**
     * {@code symbols} counts the start, the data, the check and the stop pattern, which spans
     * 13 modules where every other symbol spans 11. {@code shifts}, when given, moves each symbol
     * by that many modules.
     */
    private static Fit fit(FitWindow window, double left, double right, int symbols, double sigma, double[] shifts) {
        double module = (right - left) / (11 * symbols + 2);
        double[][] costs = new double[symbols][];
        for (int k = 0; k < symbols; k++) {
            double x = left + (11 * k + (shifts == null ? 0 : shifts[k])) * module;
            costs[k] = new double[STOP + 1];
            Arrays.fill(costs[k], Double.POSITIVE_INFINITY);
            boolean stop = k == symbols - 1;
            if (!window.code128(x, module, sigma, stop ? 13 : 11)) {
                return null;
            }
            if (stop) {
                costs[k][STOP] = window.cost(DARK[STOP]);
                continue;
            }
            int low = k == 0 ? 103 : 0;
            int high = k == 0 ? 105 : 102;
            for (int value = low; value <= high; value++) {
                costs[k][value] = window.cost(DARK[value]);
            }
        }
        // Cheapest prefix for each weighted sum modulo 103; the check symbol closes it.
        double[] best = new double[103];
        double[] next = new double[103];
        // Values 0..105 fit in a signed byte. Only the data and start need a
        // back pointer, and the previous sum follows from the value itself.
        byte[] chosen = new byte[(symbols - 2) * 103];
        Arrays.fill(best, Double.POSITIVE_INFINITY);
        for (int value = 103; value <= 105; value++) {
            if (costs[0][value] < best[value % 103]) {
                best[value % 103] = costs[0][value];
                chosen[value % 103] = (byte) value;
            }
        }
        for (int k = 1; k <= symbols - 3; k++) {
            Arrays.fill(next, Double.POSITIVE_INFINITY);
            for (int sum = 0; sum < 103; sum++) {
                if (best[sum] == Double.POSITIVE_INFINITY) {
                    continue;
                }
                for (int value = 0; value <= 102; value++) {
                    double total = best[sum] + costs[k][value];
                    int to = (sum + k * value) % 103;
                    if (total < next[to]) {
                        next[to] = total;
                        chosen[k * 103 + to] = (byte) value;
                    }
                }
            }
            double[] swap = best;
            best = next;
            next = swap;
        }
        int check = -1;
        double total = Double.POSITIVE_INFINITY;
        for (int sum = 0; sum < 103; sum++) {
            double withCheck = best[sum] + costs[symbols - 2][sum];
            if (withCheck < total) {
                total = withCheck;
                check = sum;
            }
        }
        if (check < 0) {
            return null;
        }
        int[] values = new int[symbols];
        values[symbols - 1] = STOP;
        values[symbols - 2] = check;
        for (int k = symbols - 3, sum = check; k >= 0; k--) {
            values[k] = chosen[k * 103 + sum];
            if (k > 0) {
                sum = Math.floorMod(sum - k * values[k], 103);
            }
        }
        boolean changed = false;
        double margin = Double.POSITIVE_INFINITY;
        for (int k = 0; k < symbols - 1; k++) {
            double own = costs[k][values[k]];
            double runnerUp = Double.POSITIVE_INFINITY;
            for (int value = 0; value < STOP; value++) {
                if (value == values[k]) {
                    continue;
                }
                if (costs[k][value] < own) {
                    changed = true;
                }
                runnerUp = Math.min(runnerUp, costs[k][value]);
            }
            if (k > 0) {
                margin = Math.min(margin, runnerUp - own);
            }
        }
        Code128Decoder.Span read = Code128Decoder.decodeSpan(modules(values));
        if (read == null) {
            return null;
        }
        return new Fit(read.text(), read.identifier(), (total + costs[symbols - 1][STOP]) / symbols, margin, changed, left, right);
    }

    /** The symbol values as modules between quiet zones, for {@link Code128Decoder#decode(boolean[])}. */
    private static boolean[] modules(int[] values) {
        boolean[] out = new boolean[24 + 11 * values.length + 2];
        int at = 12;
        for (int value : values) {
            int[] widths = value == STOP ? STOP_PATTERN : Code128Decoder.PATTERNS[value];
            boolean bar = true;
            for (int width : widths) {
                for (int i = 0; i < width; i++) {
                    out[at++] = bar;
                }
                bar = !bar;
            }
        }
        return out;
    }

    private static boolean[][] darkModules() {
        boolean[][] out = new boolean[STOP + 1][];
        for (int value = 0; value <= STOP; value++) {
            int[] widths = value == STOP ? STOP_PATTERN : Code128Decoder.PATTERNS[value];
            int modules = value == STOP ? 13 : 11;
            boolean[] dark = new boolean[modules + 1];
            int at = 0;
            boolean bar = true;
            for (int width : widths) {
                for (int i = 0; i < width; i++) {
                    dark[at++] = bar;
                }
                bar = !bar;
            }
            dark[modules] = true;
            out[value] = dark;
        }
        return out;
    }

}
