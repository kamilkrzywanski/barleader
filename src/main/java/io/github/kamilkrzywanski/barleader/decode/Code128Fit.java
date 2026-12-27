/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.image.PixelMap;

import java.util.Arrays;
import java.util.function.BooleanSupplier;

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

    // A clipped strip can look like a short Code 128 or even an EAN-8. A band
    // spanning the whole symbol can also lose FNC1 and switch code sets. Veto
    // only when two disjoint bands show the same longer GS1-128. The caller
    // keeps looking, so an invalid print can never supply replacement text.
    static boolean conflictsWithGs1(GrayU8 image, BarcodeHit hit) {
        if (image == null || hit.corners().size() != 2) {
            return false;
        }
        boolean strip = "code128-fit".equals(hit.attempt());
        boolean shortRetail = hit.symbology() == Symbology.EAN_8 && "scan-rows-8-2".equals(hit.attempt());
        boolean plain = hit.symbology() == Symbology.CODE_128 && "]C0".equals(hit.details().identifier())
                && (strip || "linear-band".equals(hit.attempt()));
        if (!shortRetail && !plain) {
            return false;
        }
        ImagePoint a = hit.corners().get(0);
        ImagePoint b = hit.corners().get(1);
        double length = Math.hypot(b.x() - a.x(), b.y() - a.y());
        if (length < 45 || length > 330) {
            return false;
        }
        double dx = (b.x() - a.x()) / length;
        double dy = (b.y() - a.y()) / length;
        boolean clipped = strip || shortRetail;
        int pad = clipped ? Math.min(140, (int) length + 12) : 8;
        int width = (int) Math.ceil(length) + 2 * pad + 1;
        PixelMap map = (x, y) -> new ImagePoint(a.x() + (x - pad) * dx - y * dy, a.y() + (x - pad) * dy + y * dx);
        Shapes shapes = new Shapes(true);
        double[] center = Shapes.sharpest(image, map, width, 0);
        int[] print = shapes.conflict(center, pad, hit);
        if (print == null && !strip) {
            return false;
        }
        // Each profile includes three pixels on each side of its center.
        for (int offset : new int[]{7, -7}) {
            double[] line = Shapes.sharpest(image, map, width, offset);
            int[] near = shapes.conflict(line, pad, hit);
            if (near == null) {
                continue;
            }
            if (Arrays.equals(near, print)) {
                return true;
            }
            if (strip && print == null && sameBars(ProjectedProfile.sample(image, map, width, 0, 0, 0), line, pad)) {
                double[] far = Shapes.sharpest(image, map, width, 2 * offset);
                if (Arrays.equals(near, shapes.conflict(far, pad, hit))) {
                    return true;
                }
            }
        }
        return false;
    }

    // A clipped strip can be complete only to one side of the reported row.
    // Two profiles on that side can also come from a different label. Check
    // the reported line alone: a wider band may include the other label.
    // Allow two pixels of drift between lines from the slant of the bars.
    private static boolean sameBars(double[] center, double[] near, int pad) {
        int start = pad * GrayProfile.FINE;
        int end = center.length - start;
        double[] reference = Arrays.copyOfRange(center, start, end);
        double[] shifted = new double[reference.length];
        for (int shift = -2 * GrayProfile.FINE; shift <= 2 * GrayProfile.FINE; shift++) {
            System.arraycopy(near, start + shift, shifted, 0, shifted.length);
            if (HitCollector.matchingRows(reference, shifted)) {
                return true;
            }
        }
        return false;
    }

    private record Print(int[] symbols, double cost, double margin) {
        boolean startsGs1C() {
            return symbols[0] == 105 && symbols[1] == 102; // Start C, FNC1
        }
    }

    // Small labels have few samples per symbol. Compare a normalized window
    // with blurred templates sampled every half module. Both windows have unit
    // power, so 1 - correlation squared is the unexplained fraction of power.
    // Keep the templates lazy and the scratch arrays local to a single read.
    private static final class Shapes {
        private final int geometries;
        private final double[] shifts;

        Shapes(boolean segment) {
            shifts = segment ? WIDER : SHIFTS;
            geometries = segment ? 32 : 24;
            score = new double[geometries];
            starts = new double[geometries];
            widths = new double[geometries];
            levels = new int[geometries];
            sizes = new int[geometries];
        }

        private static final double[] WIDER = {-0.5, -0.25, 0, 0.25, 0.5};
        private static final double[] BLURS = {.55, .7, .85, 1, 1.15};
        private static final int LOW = 4;
        private static final int HIGH = 19;
        private static final float[][][] TEMPLATES = templates();

        private static float[][][] templates() {
            float[][][] result = new float[HIGH + 1][STOP + 1][];
            for (int k = LOW; k <= HIGH; k++) {
                double sigma = .1 * k;
                for (int v = 0; v <= STOP; v++) {
                    int n = DARK[v].length * 2;
                    float[] t = result[k][v] = new float[n];
                    double mean = 0;
                    for (int j = 0; j < n; j++) {
                        double u = (j - 1) * .5;
                        for (int m = 0; m < DARK[v].length; m++) {
                            if (DARK[v][m]) {
                                t[j] += GrayProfile.phi((m - u) / sigma) - GrayProfile.phi((m + 1 - u) / sigma);
                            }
                        }
                        mean += t[j];
                    }
                    mean /= n;
                    double power = 0;
                    for (int j = 0; j < n; j++) {
                        t[j] -= mean;
                        power += t[j] * t[j];
                    }
                    double scale = 1 / Math.sqrt(power);
                    for (int j = 0; j < n; j++) {
                        t[j] *= scale;
                    }
                }
            }
            return result;
        }

        private final double[] window = new double[28];
        private final double[] score;
        private final double[] starts;
        private final double[] widths;
        private final int[] levels;
        private final int[] sizes;

        private boolean sample(double[] g, double x, double pitch, int n) {
            double a = (x - .5 * pitch) * GrayProfile.FINE;
            double step = .5 * pitch * GrayProfile.FINE;
            if (a < 0 || a + (n - 1) * step >= g.length - 1) {
                return false;
            }
            double sum = 0;
            double squares = 0;
            for (int j = 0; j < n; j++) {
                double f = a + j * step;
                int p = (int) f;
                double v = g[p] + (f - p) * (g[p + 1] - g[p]);
                window[j] = v;
                sum += v;
                squares += v * v;
            }
            double power = squares - sum * sum / n;
            if (power < n * 4) {
                return false;
            }
            double scale = 1 / Math.sqrt(power);
            for (int j = 0; j < n; j++) {
                window[j] = (window[j] - sum / n) * scale;
            }
            return true;
        }

        private double cost(float[] template) {
            double dot = 0;
            for (int i = 0; i < template.length; i++) {
                dot += template[i] * window[i];
            }
            return dot > 0 ? 1 - dot * dot : 1;
        }

        // Screen possible symbol counts, widths and blur on the known start
        // and stop patterns before paying for the data symbols.
        private boolean screen(double[] g) {
            double[] ends = GrayProfile.edges(g, .5);
            if (ends == null) {
                return false;
            }
            Arrays.fill(score, .60);
            int min = Math.max(6, (int) ((ends[1] - ends[0]) / 19));
            for (int count = min; ; count++) {
                int modules = count * 11 + 2;
                double pitch = (ends[1] - ends[0]) / modules;
                if (pitch < MIN_MODULE) {
                    break;
                }
                if (pitch > 1.65) {
                    continue;
                }
                for (double sigma : BLURS) {
                    int level = Math.min(HIGH, Math.max(LOW, (int) Math.round(10 * sigma / pitch)));
                    float[][] t = TEMPLATES[level];
                    for (double shift : shifts) {
                        double start = ends[0] + shift;
                        if (!sample(g, start, pitch, 24)) {
                            continue;
                        }
                        double first = Math.min(cost(t[103]), Math.min(cost(t[104]), cost(t[105])));
                        if (first >= score[geometries - 1]) {
                            continue;
                        }
                        for (double other : shifts) {
                            double right = ends[1] + other;
                            double width = (right - start) / modules;
                            if (!sample(g, right - 13 * width, width, 28)) {
                                continue;
                            }
                            double sum = first + cost(t[STOP]);
                            if (sum >= score[geometries - 1]) {
                                continue;
                            }
                            int k = geometries - 1;
                            while (k > 0 && score[k - 1] > sum) {
                                score[k] = score[k - 1];
                                starts[k] = starts[k - 1];
                                widths[k] = widths[k - 1];
                                levels[k] = levels[k - 1];
                                sizes[k] = sizes[k - 1];
                                k--;
                            }
                            score[k] = sum;
                            starts[k] = start;
                            widths[k] = width;
                            levels[k] = level;
                            sizes[k] = count;
                        }
                    }
                }
            }
            return score[0] < .60;
        }

        // Among possible slants, keep the sharpest transitions one pixel apart.
        private static double[] sharpest(GrayU8 image, PixelMap map, int width, int y) {
            double max = -1;
            double[] sharpest = null;
            for (int j = -2; j <= 2; j++) {
                double[] profile = ProjectedProfile.sample(image, map, width, y, 3, j * .125);
                double energy = 0;
                for (int i = GrayProfile.FINE; i < profile.length; i++) {
                    double change = profile[i] - profile[i - GrayProfile.FINE];
                    energy += change * change;
                }
                if (energy > max) {
                    sharpest = profile;
                    max = energy;
                }
            }
            return sharpest;
        }

        private int[] conflict(double[] sharpest, int pad, BarcodeHit hit) {
            // The row may cover only part of a longer GS1-128. The extended
            // span must contain the candidate and cross no quiet zone.
            if (!"linear-band".equals(hit.attempt())) {
                for (int[] span : GrayProfile.spans(sharpest)) {
                    if (span[0] > pad * GrayProfile.FINE || span[1] < sharpest.length - pad * GrayProfile.FINE) {
                        continue;
                    }
                    double[] g = Arrays.copyOfRange(sharpest, span[0], span[1]);
                    double[] ends = GrayProfile.edges(g, .5);
                    if (ends == null) {
                        continue;
                    }
                    // Allow four pixels of drift at each end from tilt. The
                    // longer print must extend by at least twice that much.
                    double left = span[0] * STEP + ends[0];
                    double right = span[0] * STEP + ends[1];
                    double end = sharpest.length * STEP - pad;
                    if (left > pad + 4 || right < end - 4 || right - left < end - pad + 8) {
                        continue;
                    }
                    Print p = evidence(g);
                    if (p != null && p.startsGs1C()) {
                        return p.symbols;
                    }
                }
                return null;
            }
            // With the same endpoints, insist on a valid longer payload as
            // well. A mere disagreement between the two decoders is not enough.
            Print p = evidence(sharpest);
            if (p == null || !p.startsGs1C()) {
                return null;
            }
            Code128Decoder.Span read = Code128Decoder.decodeSpan(modules(p.symbols));
            return read != null && "]C1".equals(read.identifier()) && read.text().length() > hit.text().length()
                    ? p.symbols : null;
        }

        // A veto needs a cleaner match than a read (cost .20, margin .05).
        private Print evidence(double[] g) {
            Print best = printed(g, null);
            best = printed(GrayProfile.reversed(g), best);
            return best == null || best.cost > .12 || best.margin < .09 ? null : best;
        }

        // Checksum and margin play no role in choosing the most likely print.
        private Print printed(double[] g, Print best) {
            if (screen(g)) {
                for (int i = 0; i < 6 && score[i] < .60; i++) {
                    Print p = pick(g, sizes[i], starts[i], widths[i], levels[i], 0);
                    if (p != null && (best == null || p.cost < best.cost)) {
                        best = p;
                    }
                }
            }
            return best;
        }

        private Fit search(double[] g) {
            if (!screen(g)) {
                return null;
            }
            Fit best = null;
            for (int i = 0; i < geometries && score[i] < .60; i++) {
                Print p = pick(g, sizes[i], starts[i], widths[i], levels[i], MIN_MARGIN);
                if (p == null || best != null && p.cost >= best.cost) {
                    continue;
                }
                // Never change a winner to satisfy the check symbol.
                Code128Decoder.Span read = Code128Decoder.decodeSpan(modules(p.symbols));
                if (read != null) {
                    best = new Fit(read.text(), read.identifier(), p.cost, p.margin, false,
                            starts[i], starts[i] + widths[i] * (11 * sizes[i] + 2), widths[i]);
                }
            }
            if (best == null) {
                return adjusted(g, sizes[0], starts[0], widths[0], levels[0]);
            }
            return best;
        }

        private record Match(int symbol, double cost, double margin) {
        }

        private Match closest(float[][] templates, int i, boolean stop) {
            int low = stop ? STOP : i == 0 ? 103 : 0;
            int high = stop ? STOP : i == 0 ? 105 : 102;
            double best = Double.POSITIVE_INFINITY;
            double second = Double.POSITIVE_INFINITY;
            int winner = low;
            for (int v = low; v <= high; v++) {
                double c = cost(templates[v]);
                if (c < best) {
                    second = best;
                    best = c;
                    winner = v;
                } else if (c < second) {
                    second = c;
                }
            }
            return new Match(winner, best, second - best);
        }

        // Choose neighbouring shifts jointly. A character can move by at most
        // a quarter module relative to its immediate predecessor.
        private Fit adjusted(double[] g, int n, double start, double width, int level) {
            float[][] t = TEMPLATES[level];
            int states = OFFSETS.length;
            double[] prev = new double[states];
            double[] cur = new double[states];
            byte[] parent = new byte[states * n];
            int[] values = new int[states * n];
            double[] margins = new double[states * n];
            for (int i = 0; i < n; i++) {
                boolean stop = i == n - 1;
                for (int k = 0; k < states; k++) {
                    int slot = i * states + k;
                    double x = start + (i * 11 + OFFSETS[k]) * width;
                    if (!sample(g, x, width, stop ? 28 : 24)) {
                        cur[k] = Double.POSITIVE_INFINITY;
                        continue;
                    }
                    Match match = closest(t, i, stop);
                    values[slot] = match.symbol;
                    margins[slot] = match.margin;
                    int from = k;
                    if (k > 0 && prev[k - 1] < prev[from]) {
                        from = k - 1;
                    }
                    if (k + 1 < states && prev[k + 1] < prev[from]) {
                        from = k + 1;
                    }
                    parent[slot] = (byte) from;
                    cur[k] = prev[from] + match.cost;
                }
                double[] swap = prev;
                prev = cur;
                cur = swap;
            }
            int last = 0;
            for (int j = 1; j < states; j++) {
                if (prev[j] < prev[last]) {
                    last = j;
                }
            }
            if (prev[last] >= MAX_COST * n) {
                return null;
            }
            int[] symbols = new int[n];
            double margin = 1;
            for (int i = n - 1, k = last; i >= 0; i--) {
                int slot = i * states + k;
                symbols[i] = values[slot];
                if (i > 0) {
                    margin = Math.min(margin, margins[slot]);
                }
                k = parent[slot];
            }
            if (margin < MIN_MARGIN) {
                return null;
            }
            Code128Decoder.Span read = Code128Decoder.decodeSpan(modules(symbols));
            return read == null ? null : new Fit(read.text(), read.identifier(), prev[last] / n, margin, false,
                    start, start + width * (11 * n + 2), width);
        }

        private Print pick(double[] g, int n, double start, double width, int level, double minMargin) {
            float[][] t = TEMPLATES[level];
            double margin = 1;
            double total = 0;
            int[] symbols = new int[n];
            for (int i = 0; i < n; i++) {
                boolean stop = i == n - 1;
                if (!sample(g, start + i * 11 * width, width, stop ? 28 : 24)) {
                    return null;
                }
                Match match = closest(t, i, stop);
                symbols[i] = match.symbol;
                if (i > 0) {
                    margin = Math.min(margin, match.margin);
                }
                total += match.cost;
                if (margin < minMargin || total >= MAX_COST * n) {
                    return null;
                }
            }
            return new Print(symbols, total / n, margin);
        }
    }

    // Several bars must be visible even before subpixel shear correction.
    private static boolean looksStriped(GrayU8 image) {
        if (image.height < 16 || image.width < 60) {
            return false;
        }
        double[] row = new double[image.width];
        for (int i = 0; i < 3; i++) {
            int y = image.height * (i == 0 ? 5 : i == 1 ? 3 : 7) / 10;
            for (int x = 0; x < row.length; x++) {
                row[x] = image.get(x, y - 1) + image.get(x, y) + image.get(x, y + 1);
            }
            if (GrayProfile.bars(row, .18) >= 7) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameLabel(Found a, Found b) {
        return a.text.equals(b.text) && a.identifier.equals(b.identifier)
                && a.upsideDown == b.upsideDown && Math.abs(a.left - b.left) < 3
                && Math.abs(a.right - b.right) < 3;
    }

    /** Only for a small input image after every ordinary attempt has missed. */
    public static Found confirmed(StripBands bands, BooleanSupplier outOfTime) {
        GrayU8 image = bands.strip;
        if (outOfTime.getAsBoolean() || !looksStriped(image)) {
            return null;
        }
        Found first = null;
        for (int i = 0; i < StripBands.count(); i++) {
            if (outOfTime.getAsBoolean() || first == null && i == StripBands.count() - 1) {
                return null;
            }
            var b = bands.band(i);
            Found f = fitBand(b, false);
            if (f == null || f.text.length() < 6 || f.right - f.left < image.width * .55) {
                continue;
            }
            if (first != null) {
                return sameLabel(first, f) ? first : null;
            }
            first = f;
        }
        return null;
    }

    private static Found fitBand(StripBands.Band band, boolean segment) {
        if (band.spans().size() != 1) {
            return null;
        }
        int[] range = band.spans().get(0);
        double[] span = Arrays.copyOfRange(band.profile(), range[0], range[1]);
        Shapes shapes = new Shapes(segment);
        Fit ahead = shapes.search(span);
        Fit behind = shapes.search(GrayProfile.reversed(span));
        // Parallel rows can alias to the same checksum-valid number when a
        // small code is tilted. A second such band is not independent evidence.
        if (weak(ahead, segment) || weak(behind, segment)) {
            return null;
        }
        return found(ahead, behind, range[0], span.length, band.y());
    }

    private static boolean weak(Fit fit, boolean segment) {
        return fit != null && (segment && fit.pitch < .80 || fit.margin < .10);
    }

    private static final double[] HEIGHTS = {0.5, 0.3, 0.7, 0.16, 0.84};

    /** Probe the source directly, using the rectified strip only for its local slope. */
    public static Found segment(GrayU8 strip, GrayU8 source, PixelMap map, BooleanSupplier outOfTime) {
        if (outOfTime.getAsBoolean() || !looksStriped(strip)) {
            return null;
        }
        int reach = Math.max(2, strip.height / 10);
        int half = Math.max(2, reach / 2);
        Found first = null;
        for (int i = 0; i < HEIGHTS.length; i++) {
            if (outOfTime.getAsBoolean() || first == null && i == HEIGHTS.length - 1) {
                return null;
            }
            int y = (int) (strip.height * HEIGHTS[i]);
            double slope = GrayProfile.shear(strip, y, Math.max(3, strip.height / 5), reach);
            double[] profile = ProjectedProfile.segment(source, map, strip.width, y, half, slope);
            var band = new StripBands.Band(y, profile, GrayProfile.spans(profile));
            Found f = fitBand(band, true);
            if (f == null || f.text.length() < 6 || f.right - f.left < strip.width * .55) {
                continue;
            }
            if (first == null) {
                first = f;
            } else if (!sameLabel(first, f)) {
                return null;
            } else if (Math.abs(first.y - y) > 2 * half) {
                return first;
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
    private record Fit(String text, String identifier, double cost, double margin, boolean checkChanged,
                       double left, double right, double pitch) {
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
        Fit best = unshifted(window, kept);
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

    private static Fit unshifted(FitWindow window, double[][] kept) {
        // Only skip the whole set. A cheaper rejected fit still displaces a
        // more expensive valid one when ranking unshifted geometries.
        if (!couldPass(window, kept)) {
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
        return best;
    }

    /** Every data and check symbol needs a clear winner, even before checking the sum. */
    private static boolean couldPass(FitWindow window, double[][] kept) {
        next: for (double[] geometry : kept) {
            if (geometry == null) {
                break;
            }
            int symbols = (int) geometry[0];
            double module = (geometry[3] - geometry[2]) / (11 * symbols + 2);
            for (int k = 1; k < symbols - 1; k++) {
                if (!window.code128(geometry[2] + 11 * k * module, module, geometry[1], 11)) {
                    continue next;
                }
                if (!choice(window, 0, 102).clear()) {
                    continue next;
                }
            }
            return true;
        }
        return false;
    }

    private record Choice(double cost, boolean clear) {
    }

    private static Choice choice(FitWindow window, int low, int high) {
        double best = Double.POSITIVE_INFINITY;
        double second = Double.POSITIVE_INFINITY;
        for (int value = low; value <= high; value++) {
            double cost = window.cost(DARK[value]);
            second = Math.min(second, Math.max(cost, best));
            best = Math.min(best, cost);
        }
        return new Choice(best, second - best >= MIN_MARGIN);
    }

    /**
     * Each symbol's shift from {@link #OFFSETS}, neighbours at most one step apart, that minimises
     * the sum of every symbol's cheapest pattern at its shift. Null when a window leaves the
     * profile or no shift can meet the margin for a data or check symbol.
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
            boolean possible = k == 0 || stop;
            for (int o = 0; o < n; o++) {
                if (!window.code128(left + (11 * k + OFFSETS[o]) * module, module, sigma, stop ? 13 : 11)) {
                    return null;
                }
                Choice choice = choice(window, low, high);
                double cheapest = choice.cost();
                possible |= choice.clear();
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
            if (!possible) {
                return null;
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
        return new Fit(read.text(), read.identifier(), (total + costs[symbols - 1][STOP]) / symbols, margin, changed, left, right, (right - left) / (11 * symbols + 2));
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
