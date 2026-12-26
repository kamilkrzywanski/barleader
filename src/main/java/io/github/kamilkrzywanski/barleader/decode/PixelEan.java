/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.util.Arrays;
import java.util.function.IntBinaryOperator;

/**
 * An isolated horizontal EAN-13 or UPC-A may have fewer pixels than its 95 modules.
 * Fit the fraction of each pixel covered by bars, taking only the integer positions
 * of the shear-corrected profile. Each digit competes against all its patterns,
 * including those that would give invalid parity or a wrong check digit.
 */
public final class PixelEan {
    public static final String ATTEMPT = "ean-pixels";

    private static final int GUARD = -1;

    private enum Layout {
        THIRTEEN(6, 20, .53, 1.06),
        EIGHT(4, 10, .74, 1.5);

        final int digitsPerSide;
        final int patterns;
        final int modules;
        final int leading;
        final double minPitch;
        final double maxPitch;
        final byte[][] triples;

        Layout(int digitsPerSide, int patterns, double minPitch, double maxPitch) {
            this.digitsPerSide = digitsPerSide;
            this.patterns = patterns;
            this.modules = 11 + 14 * digitsPerSide;
            this.leading = digitsPerSide == 6 ? 1 : 0; // EAN-13 encodes the first digit in the parity.
            this.minPitch = minPitch;
            this.maxPitch = maxPitch;
            this.triples = triples(modules, patterns, digitsPerSide);
        }

        int digit(int module) {
            int middle = 3 + digitsPerSide * 7;
            if (module >= 3 && module < middle) {
                return (module - 3) / 7;
            }
            if (module >= middle + 5 && module < modules - 3) {
                return digitsPerSide + (module - middle - 5) / 7;
            }
            return GUARD;
        }
    }

    private static final double MAX_MEAN_ERROR = 0.01;
    private static final double MIN_GAP = 0.02;

    /** Limit the extra work on misses to the range tested on small source images. */
    public static boolean supports(GrayU8 image) {
        return image.width >= 70 && image.width <= 170 && image.height >= 16 && image.height <= 96;
    }

    /** Require two bands to agree at the same position, without using parity or checksum to choose digits. */
    public static EanHalves.Found read(GrayU8 image) {
        StripBands bands = new StripBands(image);
        EanHalves.Found direct = read(bands, Pass.ORIGINAL);
        return direct != null ? direct : read(bands, Pass.DEBLUR);
    }

    /** Evidence against a result only. Never return the invalid number as a hit. */
    static EanHalves.Found invalidPrint(GrayU8 image) {
        return read(new StripBands(image), Pass.INVALID_PRINT);
    }

    private enum Pass { ORIGINAL, DEBLUR, INVALID_PRINT }

    private static EanHalves.Found read(StripBands bands, Pass pass) {
        boolean validChecksum = pass != Pass.INVALID_PRINT;
        Pick[] previous = new Pick[StripBands.count()];
        int accepted = 0;
        for (int i = 0; i < StripBands.count(); i++) {
            if (accepted == 0 && i == StripBands.count() - 1) {
                break;
            }
            var band = bands.band(i);
            if (band.spans().size() != 1) {
                continue;
            }
            Pick p = fit(band.profile(), band.spans().get(0), pass == Pass.DEBLUR);
            if (p == null || p.error > MAX_MEAN_ERROR || p.gap < MIN_GAP
                    || p.text.charAt(0) == '?' || UpcEanDecoder.gtin(p.text) != validChecksum) {
                continue;
            }
            for (int j = 0; j < accepted; j++) {
                Pick q = previous[j];
                if (p.text.equals(q.text) && p.reversed == q.reversed
                        && Math.abs(p.left - q.left) < 3 && Math.abs(p.right - q.right) < 3) {
                    return new EanHalves.Found(p.text, p.left, p.right, band.y(), p.reversed);
                }
            }
            previous[accepted++] = p;
        }
        return null;
    }

    /** A label directly above or below the candidate may have the same endpoints. */
    static boolean samePrintOnRow(GrayU8 image, int y, EanHalves.Found print) {
        if (y < 0 || y >= image.height) {
            return false;
        }
        double[] profile = GrayProfile.profile(image, y, 1, 0);
        var spans = GrayProfile.spans(profile);
        if (spans.size() != 1) {
            return false;
        }
        Pick candidate = fit(profile, spans.get(0), false);
        // Three rows are noisier than a whole band. Still require the exact printed digits.
        return candidate != null && candidate.error <= 2 * MAX_MEAN_ERROR
                && candidate.reversed == print.upsideDown() && candidate.text.equals(print.text())
                && Math.abs(candidate.left - print.left()) < 4 && Math.abs(candidate.right - print.right()) < 4;
    }

    // On very narrow EAN-8, binarization can change two digits and leave a valid checksum.
    // Read the original pixels directly along the closer raster axis. A fit on the reported
    // line and both neighbours must favour the same digits without using their checksum.
    static String alternativeEight(GrayU8 image, BarcodeHit hit, IntBinaryOperator samples) {
        ImagePoint a = hit.corners().get(0);
        ImagePoint b = hit.corners().get(1);
        double w = Math.abs(b.x() - a.x());
        double h = Math.abs(b.y() - a.y());
        double length = Math.hypot(w, h);
        if (length < 52 || length > 92 || Math.min(w, h) > .3 * length) {
            return null;
        }
        int cx = (int) Math.round((a.x() + b.x()) * .5);
        int cy = (int) Math.round((a.y() + b.y()) * .5);
        int half = (int) Math.ceil(length * .5);
        Pick center = row(image, samples, w >= h, cx, cy, half);
        if (center == null || center.text.equals(hit.text())) {
            return null;
        }
        for (int d : new int[]{-3, 3}) {
            Pick other = row(image, samples, w >= h, cx + (w >= h ? 0 : d), cy + (w >= h ? d : 0), half);
            if (other == null || !other.text.equals(center.text) || center.reversed != other.reversed
                    || Math.abs(center.left - other.left) > 2 || Math.abs(center.right - other.right) > 2) {
                return null;
            }
        }
        return center.text;
    }

    private static Pick row(GrayU8 image, IntBinaryOperator samples, boolean horizontal, int x, int y, int half) {
        int radius = half + 14;
        int dx = horizontal ? 1 : 0;
        int dy = horizontal ? 0 : 1;
        if (x - dx * radius < 0 || y - dy * radius < 0
                || x + dx * radius >= image.width || y + dy * radius >= image.height) {
            return null;
        }
        double[] ink = new double[2 * radius + 1];
        for (int i = -radius; i <= radius; i++) {
            int px = x + i * dx, py = y + i * dy;
            ink[i + radius] = samples == null ? image.get(px, py) : samples.applyAsInt(px, py);
        }
        Pick pick = fit(ink, 0, Layout.EIGHT);
        // As in samePrintOnRow, allow more noise in one row. Require a larger
        // gap to the second-best number and a close match to both endpoints.
        if (pick == null || pick.error >= 2 * MAX_MEAN_ERROR || pick.gap <= .08
                || Math.abs((pick.left + pick.right) * .5 - radius) > 4
                || Math.abs(pick.right - pick.left - 2 * half) > 9) {
            return null;
        }
        return pick;
    }

    private static byte[][] triples(int modules, int patterns, int digitsPerSide) {
        // A pixel can reach the module on each side. The outer modules of a digit
        // are fixed, so the variable part always belongs to just one digit.
        byte[][] codes = new byte[modules + 2][patterns];
        for (int i = 0; i < patterns; i++) {
            String left = UpcEanDecoder.oddDigit(i % 10);
            String right = left.replace('0', 'x').replace('1', '0').replace('x', '1');
            if (i >= 10) {
                left = new StringBuilder(right).reverse().toString();
            }
            String label = "00101" + left.repeat(digitsPerSide) + "01010" + right.repeat(digitsPerSide) + "10100";
            for (int j = 0; j < codes.length; j++) {
                codes[j][i] = (byte) Integer.parseInt(label.substring(j, j + 3), 2);
            }
        }
        return codes;
    }

    private final Layout layout;
    private final double[] ink;
    private final double[] cost = new double[8];
    private final double[] loss;
    private final char[] chars;
    private double best = Double.POSITIVE_INFINITY;
    private double other = Double.POSITIVE_INFINITY;
    private String text;
    private double left;
    private double right;
    private boolean reversed;

    private record Pick(String text, double error, double gap, double left, double right, boolean reversed) {
    }

    private PixelEan(double[] ink, Layout layout) {
        this.layout = layout;
        this.loss = new double[layout.patterns];
        this.chars = new char[2 * layout.digitsPerSide + layout.leading];
        this.ink = ink;
    }

    private static Pick fit(double[] profile, int[] span, boolean deblur) {
        int begin = (span[0] + GrayProfile.FINE - 1) / GrayProfile.FINE;
        int n = (span[1] - 1) / GrayProfile.FINE - begin + 1;
        // The span includes some quiet zone on both sides. Classify just the centre
        // after estimating the background from the first and last four pixels.
        if (n < 59 || n > 118) {
            return null;
        }
        double[] ink = new double[n];
        for (int i = 0; i < n; i++) {
            ink[i] = profile[(i + begin) * GrayProfile.FINE];
        }
        if (deblur) {
            undoBlur(ink);
        }
        return fit(ink, begin, Layout.THIRTEEN);
    }

    private static Pick fit(double[] ink, int begin, Layout layout) {
        int n = ink.length;
        double white = 0;
        double dark = 255;
        for (int i = 0; i < n; i++) {
            double sample = ink[i];
            dark = Math.min(dark, sample);
            if (i < 4 || i >= n - 4) {
                white += sample / 8;
            }
        }
        if (white - dark < 35) {
            return null;
        }
        for (int i = 0; i < n; i++) {
            ink[i] = (white - ink[i]) / (white - dark);
        }
        int start = 0, end = n;
        while (start < n && ink[start] < .25) {
            start++;
        }
        while (end > start && ink[end - 1] < .25) {
            end--;
        }
        if (end - start < (layout == Layout.EIGHT ? 49 : 53) || end - start > 100 || start < 2 || end + 2 > n) {
            return null;
        }
        var grid = new PixelEan(ink, layout);
        // Locate both edges to an eighth of a pixel, then refine only the winning direction.
        for (int i = -4; i <= 8; i++) {
            for (int j = -4; j <= 8; j++) {
                double l = start + i / 8.0, r = end - j / 8.0;
                grid.tryGrid(l, r, false);
                grid.tryGrid(n - r, n - l, true);
            }
        }
        if (grid.text == null) {
            return null;
        }
        double x = grid.left, y = grid.right;
        boolean rev = grid.reversed;
        for (int i = -3; i <= 3; i++) {
            for (int j = -3; j <= 3; j++) {
                grid.tryGrid(x + i / 32.0, y + j / 32.0, rev);
            }
        }
        double l = grid.reversed ? n - grid.right : grid.left;
        double r = grid.reversed ? n - grid.left : grid.right;
        return new Pick(grid.text, grid.best / (r - l), grid.other - grid.best, begin + l - .5,
                begin + r - .5, grid.reversed);
    }

    /**
     * Solve the tridiagonal system for a horizontal three-pixel blur, replicating the
     * outer samples inside the quiet zone. A weight of .13 on either side recovered
     * 41 more BarBeR reductions without a new wrong number in 4,800 attempts.
     */
    private static void undoBlur(double[] samples) {
        double side = .13;
        double[] above = new double[samples.length];
        int last = samples.length - 1;
        double diagonal = 1 - side;
        samples[0] /= diagonal;
        above[0] = side / diagonal;
        for (int i = 1; i <= last; i++) {
            diagonal = (i == last ? 1 - side : 1 - 2 * side) - side * above[i - 1];
            above[i] = side / diagonal;
            samples[i] = (samples[i] - side * samples[i - 1]) / diagonal;
        }
        for (int i = last - 1; i >= 0; i--) {
            samples[i] -= above[i] * samples[i + 1];
        }
    }

    private void tryGrid(double l, double r, boolean reverse) {
        double pitch = (r - l) / layout.modules;
        if (pitch < layout.minPitch || pitch > layout.maxPitch) {
            return;
        }
        double guards = 0;
        Arrays.fill(loss, 0);
        int parity = 0;
        double total = 0;
        double gap = Double.POSITIVE_INFINITY;
        // Sum of squared errors only increases. A total of 2.5 leaves room to refine
        // the edges before enforcing the tighter per-pixel limit.
        double ceiling = Math.min(other, 2.5);
        int previous = GUARD;
        for (int x = 0; x <= ink.length; x++) {
            int m = x < ink.length ? (int) Math.floor((x + .5 - l) / pitch) : layout.modules + 1;
            int part = layout.digit(m);
            if (previous != part && previous != GUARD) {
                int count = previous < layout.digitsPerSide ? layout.patterns : 10;
                int pick = 0;
                double first = loss[0], second = Double.POSITIVE_INFINITY;
                for (int i = 1; i < count; i++) {
                    double val = loss[i];
                    if (val < first) {
                        second = first;
                        first = val;
                        pick = i;
                    } else if (val < second) {
                        second = val;
                    }
                }
                gap = Math.min(gap, second - first);
                total += first;
                Arrays.fill(loss, 0);
                if (total + guards > ceiling) {
                    return;
                }
                if (layout == Layout.THIRTEEN && previous < 6) {
                    parity = 2 * parity + pick / 10;
                }
                chars[previous + layout.leading] = (char) ('0' + pick % 10);
            }
            previous = part;
            if (m < -1 || m > layout.modules) {
                continue;
            }
            pixelCosts(x, m, l, pitch, reverse);
            byte[] pattern = layout.triples[m + 1];
            if (part == GUARD) {
                guards += cost[pattern[0]];
            } else {
                int count = part < layout.digitsPerSide ? layout.patterns : 10;
                for (int j = 0; j < count; j++) {
                    loss[j] += cost[pattern[j]];
                }
            }
        }
        total += guards;
        recordFit(l, r, reverse, total, gap, parity);
    }

    private void pixelCosts(int x, int m, double l, double pitch, boolean reverse) {
        // The pixel centre is in module m. The left neighbour covers a, the right
        // neighbour covers c. The middle module covers the remainder.
        double a = Math.max(0, l + m * pitch - x);
        double c = Math.max(0, x + 1 - (l + (m + 1) * pitch));
        double sample = ink[reverse ? ink.length - 1 - x : x];
        cost[0] = sample * sample;
        cost[1] = square(sample - c);
        cost[2] = square(sample - (1 - a - c));
        cost[3] = square(sample - (1 - a));
        cost[4] = square(sample - a);
        cost[5] = square(sample - a - c);
        cost[6] = square(sample - (1 - c));
        cost[7] = square(sample - 1);
    }

    private void recordFit(double l, double r, boolean reverse, double total, double gap, int parity) {
        if (layout == Layout.THIRTEEN) {
            int lead = UpcEanDecoder.leadingDigit(parity);
            chars[0] = lead < 0 ? '?' : (char) ('0' + lead);
        }
        boolean different = text == null;
        for (int i = 0; !different && i < chars.length; i++) {
            different = chars[i] != text.charAt(i);
        }
        if (total < best) {
            if (different) {
                other = best;
                text = new String(chars);
            }
            best = total;
            left = l;
            right = r;
            reversed = reverse;
        } else if (different) {
            other = Math.min(other, total);
        }
        // The closest competitor on this grid changes just the least certain digit.
        other = Math.min(other, total + gap);
    }

    private static double square(double v) {
        return v * v;
    }
}
