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
 * Code 39 with narrow bars of about a pixel, read by fitting the gray profile of a strip whose bars are
 * about vertical, as {@link Code128Fit} reads Code 128. Each character is nine bars and spaces, three of
 * them wide, with a space after it; how wide the wide ones and that space are differs from label to label.
 * The number of characters, those widths, the blur and where the symbol ends come from how well the
 * asterisks at both ends fit. Each character is then moved to where its cheapest pattern fits best, and
 * the pattern with the least residual there is read.
 *
 * <p>Code 39 has no check character to rely on, so a read counts only when every character fits clearly
 * better than its runner-up and two of the three bands of the strip read the same text. On BarBeR this
 * reads 13 labelled codes in fast mode with findAll that no threshold reads, on tags photographed at
 * 640 by 480 pixels and on excise stamps.
 */
public final class Code39Fit {
    private static final double STEP = GrayProfile.STEP;
    private static final double MIN_MODULE = 0.6;
    private static final double MAX_MODULE = 3.5;
    private static final double[] SIGMAS = {0.7, 0.9, 1.1, 1.3};
    /** The blur of the first screen. */
    private static final double SIGMA = 0.9;
    /** Where the edges of the first screen are tried, in pixels from where the profile has them, and how far from those the second tries them. */
    private static final double[] COARSE = {-0.25, 0.25};
    private static final double[] SHIFTS = {-0.25, 0, 0.25, 0.5};
    /** How dark the first and the last bar have to be, of the darkest: they are narrow, and a narrow bar of a pixel stays light. */
    private static final double EDGE = 0.3;
    /** How far the profile has to rise between two bars to tell them apart, of its contrast. */
    private static final double BAR = 0.06;
    /** Shifts of one character from where a constant module puts it, in half modules. */
    private static final double[] OFFSETS = {-2, -1.5, -1, -0.5, 0, 0.5, 1, 1.5, 2};
    /** A wide bar or space in half narrow ones. */
    private static final int[] WIDE = {4, 5, 6};
    /** The least characters between the asterisks. */
    private static final int MIN_CHARS = 4;
    /** Screened geometries that get the full fit. */
    private static final int KEEP = 8;
    /** Screened geometries that are screened again at every blur. */
    private static final int REFINE = 12;
    /** The most the residuals of the two asterisks may add up to. */
    private static final double MAX_SCREEN = 0.9;
    /** The most the mean residual of a read may be, and the least a character has to fit better than its runner-up. */
    private static final double MAX_COST = 0.35;
    private static final double MIN_MARGIN = 0.05;
    private static final int ASTERISK = Code39Decoder.ASTERISK;
    /** The space between two characters in half narrow bars: one narrow bar as the standard draws it, up to three on labels. */
    private static final int[] GAP = {2, 4, 6};
    /** {@code [gap][ratio][character]}: the dark half modules of the character, its space and the bar after it. */
    private static final boolean[][][][] DARK = darkHalves();

    private Code39Fit() {
    }

    /** {@code left} and {@code right} are the outer edges in strip pixels on row {@code y}. */
    public record Found(String text, double left, double right, double y, boolean upsideDown) {
    }

    /** The text two bands of {@code bands} agree on, or null. */
    public static Found read(StripBands bands) {
        GrayU8 strip = bands.strip;
        if (strip == null || strip.width < GrayProfile.MIN_SPAN || strip.height < 6) {
            return null;
        }
        Found[] read = new Found[StripBands.count()];
        for (int band = 0; band < read.length; band++) {
            StripBands.Band b = bands.band(band);
            for (int[] span : b.spans()) {
                Found found = readSpan(b.profile(), span[0], span[1], b.y());
                if (found == null) {
                    continue;
                }
                for (int other = 0; other < band; other++) {
                    if (read[other] != null && read[other].text.equals(found.text) && read[other].upsideDown == found.upsideDown) {
                        return read[other];
                    }
                }
                read[band] = found;
            }
            if (band == 1 && read[0] == null && read[1] == null) {
                return null;
            }
        }
        return null;
    }

    private static Found readSpan(double[] profile, int from, int to, int y) {
        double[] forward = Arrays.copyOfRange(profile, from, to);
        Fit ahead = search(forward);
        Fit behind = search(GrayProfile.reversed(forward));
        boolean upsideDown = behind != null && (ahead == null || behind.cost < ahead.cost);
        Fit best = upsideDown ? behind : ahead;
        if (best == null) {
            return null;
        }
        double base = from * STEP;
        double length = (forward.length - 1) * STEP;
        double left = upsideDown ? base + length - best.right : base + best.left;
        double right = upsideDown ? base + length - best.left : base + best.right;
        return new Found(best.text, left, right, y, upsideDown);
    }

    private record Fit(String text, double cost, double left, double right) {
    }

    /** The cheapest fit of the screened geometries that counts, reading left to right, or null. */
    private static Fit search(double[] g) {
        // Five bars a character, some of them too close to tell apart.
        int bars = GrayProfile.bars(g, BAR);
        int least = Math.max(MIN_CHARS + 2, (bars + 4) / 5);
        int most = bars * 3 / 10 + 1;
        double[] edges = most < least ? null : GrayProfile.edges(g, EDGE);
        if (edges == null) {
            return null;
        }
        double left = edges[0];
        double right = edges[1];
        // Every geometry at one blur first, then the best of them at each blur and a quarter pixel either way.
        List<double[]> coarse = new ArrayList<>();
        for (int shape = 0; shape < WIDE.length * GAP.length; shape++) {
            int step = step(shape);
            for (int characters = least; characters <= most; characters++) {
                double half = (right - left) / (characters * step - gap(shape));
                if (half * 2 >= MIN_MODULE && half * 2 <= MAX_MODULE) {
                    for (double shiftLeft : COARSE) {
                        for (double shiftRight : COARSE) {
                            screen(g, coarse, characters, shape, SIGMA, left + shiftLeft, right + shiftRight);
                        }
                    }
                }
            }
        }
        List<double[]> kept = new ArrayList<>();
        for (double[] k : best(coarse, REFINE)) {
            for (double sigma : SIGMAS) {
                for (double shiftLeft : SHIFTS) {
                    for (double shiftRight : SHIFTS) {
                        screen(g, kept, (int) k[0], (int) k[1], sigma, k[3] + shiftLeft, k[4] + shiftRight);
                    }
                }
            }
        }
        kept = best(kept, KEEP);
        Fit best = null;
        for (double[] k : kept) {
            Fit fit = fit(g, k[3], k[4], (int) k[0], (int) k[1], k[2]);
            if (fit != null && (best == null || fit.cost < best.cost)) {
                best = fit;
            }
        }
        return best;
    }

    private static int gap(int shape) {
        return GAP[shape / WIDE.length];
    }

    /** Half modules from one character to the next. */
    private static int step(int shape) {
        return 12 + 3 * WIDE[shape % WIDE.length] + gap(shape);
    }

    /** Adds the geometry and how badly the asterisks at both its ends fit to {@code out}, when they may fit. */
    private static void screen(double[] g, List<double[]> out, int characters, int shape, double sigma, double left, double right) {
        double half = (right - left) / (characters * step(shape) - gap(shape));
        double start = asterisk(g, left, half, sigma, shape, true);
        if (start <= MAX_SCREEN) {
            double score = start + asterisk(g, left + step(shape) * (characters - 1) * half, half, sigma, shape, false);
            if (score <= MAX_SCREEN) {
                out.add(new double[]{characters, shape, sigma, left, right, score});
            }
        }
    }

    /** The {@code count} of {@code geometries} whose asterisks fit best. */
    private static List<double[]> best(List<double[]> geometries, int count) {
        geometries.sort((a, b) -> Double.compare(a[5], b[5]));
        return geometries.subList(0, Math.min(count, geometries.size()));
    }

    /**
     * The residual of an asterisk at {@code x}, over the variance of its window, as {@link Window#cost} gives
     * it, from the blurred edges of its bars alone: {@code first} with the bar of the character after it.
     */
    private static double asterisk(double[] g, double x, double half, double sigma, int shape, boolean first) {
        int wide = WIDE[shape % WIDE.length];
        int from = (int) Math.ceil((x - half) / STEP);
        double end = x + (first ? step(shape) : step(shape) - gap(shape)) * half;
        int to = (int) Math.floor(end / STEP);
        if (from < 0 || to >= g.length || to <= from) {
            return Double.POSITIVE_INFINITY;
        }
        double[] model = new double[to - from + 1];
        double at = x;
        for (int element = 0; element <= 10; element++) {
            // The edges of the nine elements, and of the bar of the next character.
            double sign = element % 2 == 0 ? 1 : -1;
            if (element == 10 && !first) {
                break;
            }
            for (int i = 0; i < model.length; i++) {
                model[i] += sign * GrayProfile.phi(((from + i) * STEP - at) / sigma);
            }
            at += half * (element == 9 ? gap(shape) : element < 9 && Code39Decoder.wide(ASTERISK, element) ? wide : 2);
        }
        int count = model.length;
        double sum = 0;
        double squares = 0;
        double modelSum = 0;
        double modelSquares = 0;
        double product = 0;
        for (int i = 0; i < count; i++) {
            double v = g[from + i];
            sum += v;
            squares += v * v;
            modelSum += model[i];
            modelSquares += model[i] * model[i];
            product += model[i] * v;
        }
        double variance = squares - sum * sum / count;
        double determinant = count * modelSquares - modelSum * modelSum;
        if (Math.abs(determinant) < 1e-9 || variance < 1e-6) {
            return Double.POSITIVE_INFINITY;
        }
        double slope = Math.min(-1, (count * product - modelSum * sum) / determinant);
        double white = (sum - slope * modelSum) / count;
        double residual = squares + count * white * white + slope * slope * modelSquares
                - 2 * white * sum - 2 * slope * product + 2 * white * slope * modelSum;
        return Math.max(residual, 0) / variance;
    }

    /** The characters of one geometry, each its cheapest pattern; null when one is not clear, or the whole does not fit. */
    private static Fit fit(double[] g, double left, double right, int characters, int shape, double sigma) {
        int gap = gap(shape);
        int step = step(shape);
        boolean[][] dark = DARK[shape / WIDE.length][shape % WIDE.length];
        double half = (right - left) / (characters * step - gap);
        double total = 0;
        StringBuilder text = new StringBuilder(characters);
        double[] shifts = align(g, left, half, characters, step, gap, dark, sigma);
        if (shifts == null) {
            return null;
        }
        for (int k = 0; k < characters; k++) {
            Window window = Window.of(g, left + (step * k + shifts[k]) * half, half, sigma, k == characters - 1 ? step - gap : step);
            if (window == null) {
                return null;
            }
            int best = -1;
            double own = Double.POSITIVE_INFINITY;
            double next = Double.POSITIVE_INFINITY;
            for (int value = 0; value < dark.length; value++) {
                double cost = window.cost(dark[value]);
                if (cost < own) {
                    next = own;
                    own = cost;
                    best = value;
                } else if (cost < next) {
                    next = cost;
                }
            }
            boolean end = k == 0 || k == characters - 1;
            if (best < 0 || end != (best == ASTERISK) || next - own < MIN_MARGIN) {
                return null;
            }
            total += own;
            if (!end) {
                text.append(Code39Decoder.character(best));
            }
        }
        double cost = total / characters;
        String read = cost < MAX_COST ? Code39Decoder.finish(text) : null;
        return read == null ? null : new Fit(read, cost, left, right);
    }

    /**
     * Each character's shift from {@link #OFFSETS}, neighbours at most one step apart, that minimises the sum
     * of every character's cheapest pattern at its shift. Null when a window leaves the profile.
     */
    private static double[] align(double[] g, double left, double half, int characters, int step, int gap, boolean[][] dark, double sigma) {
        int n = OFFSETS.length;
        double[][] total = new double[characters][n];
        int[][] from = new int[characters][n];
        for (int k = 0; k < characters; k++) {
            boolean end = k == 0 || k == characters - 1;
            for (int o = 0; o < n; o++) {
                Window window = Window.of(g, left + (step * k + OFFSETS[o]) * half, half, sigma, k == characters - 1 ? step - gap : step);
                double cheapest = Double.POSITIVE_INFINITY;
                if (window != null) {
                    for (int value = end ? ASTERISK : 0; value < (end ? ASTERISK + 1 : ASTERISK); value++) {
                        cheapest = Math.min(cheapest, window.cost(dark[value]));
                    }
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
            if (total[characters - 1][i] < total[characters - 1][o]) {
                o = i;
            }
        }
        if (total[characters - 1][o] == Double.POSITIVE_INFINITY) {
            return null;
        }
        double[] shifts = new double[characters];
        for (int k = characters - 1; k >= 0; k--) {
            shifts[k] = OFFSETS[o];
            o = from[k][o];
        }
        return shifts;
    }

    /** The sums one character window needs, as {@link Code128Fit}'s, over half modules. */
    private static final class Window {
        private final int count;
        private final int halves;
        private final double sum;
        private final double squares;
        private final double[] response;
        private final double[] product;
        private final double[][] overlap;

        private Window(int count, int halves, double sum, double squares) {
            this.count = count;
            this.halves = halves;
            this.sum = sum;
            this.squares = squares;
            this.response = new double[halves + 2];
            this.product = new double[halves + 2];
            this.overlap = new double[halves + 2][halves + 2];
        }

        /**
         * {@code halves} half modules of {@code width} from {@code x}, from half a module before them, where a
         * space or the quiet zone ends, to their end, with the blur of the module after them.
         */
        static Window of(double[] g, double x, double width, double sigma, int halves) {
            int first = (int) Math.ceil((x - width) / STEP);
            int last = (int) Math.floor((x + halves * width) / STEP);
            if (first < 0 || last >= g.length || last <= first) {
                return null;
            }
            int count = last - first + 1;
            double sum = 0;
            double squares = 0;
            for (int i = first; i <= last; i++) {
                sum += g[i];
                squares += g[i] * g[i];
            }
            Window window = new Window(count, halves, sum, squares);
            double[][] blurred = new double[halves + 2][count];
            double[] before = new double[count];
            double[] after = new double[count];
            for (int j = 0; j <= halves + 2; j++) {
                double at = x + j * width;
                for (int i = 0; i < count; i++) {
                    after[i] = GrayProfile.phi((at - (first + i) * STEP) / sigma);
                }
                if (j > 0) {
                    for (int i = 0; i < count; i++) {
                        double value = after[i] - before[i];
                        blurred[j - 1][i] = value;
                        window.response[j - 1] += value;
                        window.product[j - 1] += value * g[first + i];
                    }
                }
                double[] swap = before;
                before = after;
                after = swap;
            }
            GrayProfile.overlaps(blurred, window.overlap);
            return window;
        }

        /** Residual of the best fit with dark bars, over the variance of the window. */
        double cost(boolean[] dark) {
            double model = 0;
            double modelTimesProfile = 0;
            double modelSquares = 0;
            // The quiet zone, not a bar, follows the last character: its window is the space shorter.
            int used = Math.min(dark.length, halves + 2);
            for (int a = 0; a < used; a++) {
                if (!dark[a]) {
                    continue;
                }
                model += response[a];
                modelTimesProfile += product[a];
                double[] row = overlap[a];
                for (int b = 0; b < used; b++) {
                    if (dark[b]) {
                        modelSquares += row[b];
                    }
                }
            }
            double determinant = count * modelSquares - model * model;
            double variance = squares - sum * sum / count;
            if (Math.abs(determinant) < 1e-9 || variance < 1e-6) {
                return Double.POSITIVE_INFINITY;
            }
            double slope = Math.min(-1, (count * modelTimesProfile - model * sum) / determinant);
            double white = (sum - slope * model) / count;
            double residual = squares + count * white * white + slope * slope * modelSquares
                    - 2 * white * sum - 2 * slope * modelTimesProfile + 2 * white * slope * model;
            return Math.max(residual, 0) / variance;
        }
    }

    private static boolean[][][][] darkHalves() {
        boolean[][][][] out = new boolean[GAP.length][WIDE.length][Code39Decoder.CHARACTERS][];
        for (int shape = 0; shape < WIDE.length * GAP.length; shape++) {
            int ratio = shape % WIDE.length;
            int gap = GAP[shape / WIDE.length];
            for (int value = 0; value < Code39Decoder.CHARACTERS; value++) {
                // The space after the character and the first half modules of the next bar, which every character starts with.
                boolean[] dark = new boolean[12 + 3 * WIDE[ratio] + gap + 2];
                int at = 0;
                for (int element = 0; element < 9; element++) {
                    int width = Code39Decoder.wide(value, element) ? WIDE[ratio] : 2;
                    for (int i = 0; i < width; i++) {
                        dark[at++] = element % 2 == 0;
                    }
                }
                dark[at + gap] = true;
                dark[at + gap + 1] = true;
                out[shape / WIDE.length][ratio][value] = dark;
            }
        }
        return out;
    }
}
