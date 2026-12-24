/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.GrayLuminanceSource;

import java.util.Arrays;
import java.util.Set;

/**
 * An isolated horizontal EAN or UPC label rendered near one pixel per module. Gray pixels
 * retain the fraction covered by ink even where thresholding loses a bar. Fit the original
 * samples to both continuous coverage and ink rounded outwards to quarter pixels.
 */
final class RetailCoverage {
    private static final double MIN_PITCH = 0.97;
    private static final double MAX_PITCH = 1.6;
    private static final double MAX_MEAN_LOSS = 0.08 * 0.08;
    private static final double MIN_GAP = 0.08;
    private static final int PATTERNS = 20; // Ten digits in each of two parities.

    private RetailCoverage() {
    }

    static UpcEanScanner.Found read(GrayLuminanceSource source, int width, int height, Set<Symbology> formats) {
        if (width < 81 || width > 320 || height < 18 || height > 400
                || !formats.contains(Symbology.EAN_8) && !formats.contains(Symbology.EAN_13)
                && !formats.contains(Symbology.UPC_A)) {
            return null;
        }
        byte[] row = source.getRow(height / 2, null);
        int start = 0;
        int end = width;
        while (start < end && (row[start] & 255) >= 251) {
            start++;
        }
        while (end > start && (row[end - 1] & 255) >= 251) {
            end--;
        }
        int span = end - start;
        if (start < 5 || end + 5 > width || span < 65 || span > 154) {
            return null;
        }
        int gray = 0;
        for (int x = start; x < end; x++) {
            int value = row[x] & 255;
            if (value > 4 && value < 251) {
                gray++;
            }
        }
        if (gray < 8 || !repeated(source, row, height)) {
            return null;
        }

        Fit fit = new Fit(row, start, span);
        // Competing lengths and directions must agree on a unique winner before
        // applying the requested formats or checking the winning digits.
        fit.search(4, EIGHT);
        fit.search(6, THIRTEEN);
        if (fit.text == null || fit.error > span * MAX_MEAN_LOSS || fit.second - fit.error < MIN_GAP
                || !UpcEanDecoder.gtin(fit.text)) {
            return null;
        }
        String text = fit.text;
        Symbology type = text.length() == 8 ? Symbology.EAN_8 : Symbology.EAN_13;
        if (type == Symbology.EAN_13 && text.startsWith("0") && formats.contains(Symbology.UPC_A)) {
            type = Symbology.UPC_A;
            text = text.substring(1);
        }
        return formats.contains(type)
                ? new UpcEanScanner.Found(type, text, start, end - 1, height / 2, fit.reversed, "", 1, false)
                : null;
    }

    // A caption may cross one side of the centre band. Keep the same spacing
    // and three identical rows, shifting away from the caption if necessary.
    private static boolean repeated(GrayLuminanceSource source, byte[] row, int height) {
        int middle = height / 2;
        int step = height / 10;
        byte[] other = new byte[row.length];
        boolean above = Arrays.equals(row, source.getRow(middle - step, other));
        boolean below = Arrays.equals(row, source.getRow(middle + step, other));
        if (above == below) {
            return above;
        }
        int third = middle + (above ? -2 : 2) * step;
        return Arrays.equals(row, source.getRow(third, other));
    }

    private static final byte[][] EIGHT = transitions(4, 10);
    private static final byte[][] THIRTEEN = transitions(6, PATTERNS);

    // Every digit starts and ends with fixed colours. Repeating each candidate
    // therefore gives its two colours at any edge, including the digit boundaries.
    private static byte[][] transitions(int half, int count) {
        int modules = 11 + 14 * half;
        byte[][] codes = new byte[modules + 1][count];
        for (int i = 0; i < count; i++) {
            String left = UpcEanDecoder.oddDigit(i % 10);
            String right = left.replace('0', 'x').replace('1', '0').replace('x', '1');
            if (i >= 10) {
                left = new StringBuilder(right).reverse().toString();
            }
            String label = "0101" + left.repeat(half) + "01010" + right.repeat(half) + "1010";
            for (int edge = 0; edge <= modules; edge++) {
                codes[edge][i] = (byte) (2 * (label.charAt(edge) - '0') + label.charAt(edge + 1) - '0');
            }
        }
        return codes;
    }

    private static final class Fit {
        private final double[] ink;
        private final double[] costs = new double[4];
        // One block per digit, plus one for the start, middle and end guards.
        private final double[] loss = new double[13 * PATTERNS];
        private final StringBuilder digits = new StringBuilder(13);
        private double error = Double.POSITIVE_INFINITY;
        private double second = Double.POSITIVE_INFINITY;
        private String text;
        private boolean reversed;

        Fit(byte[] row, int start, int span) {
            ink = new double[span];
            for (int i = 0; i < span; i++) {
                ink[i] = 1 - (row[start + i] & 255) / 255.0;
            }
        }

        void search(int half, byte[][] codes) {
            int modules = codes.length - 1;
            if (ink.length < modules * MIN_PITCH || ink.length > modules * MAX_PITCH + 2) {
                return;
            }
            for (int turn = 0; turn < 2; turn++) {
                for (int model = 0; model < 2; model++) {
                    searchEdges(half, codes, turn == 1, model == 1);
                }
            }
        }

        // Try the subpixel positions of both outer edges at 1/16 pixel intervals.
        // The two outer samples constrain them less tightly after quarter-pixel rounding.
        private void searchEdges(int half, byte[][] codes, boolean reverse, boolean rounded) {
            int last = ink.length - 1;
            double leftWhite = 1 - ink[reverse ? last : 0];
            double rightWhite = 1 - ink[reverse ? 0 : last];
            double slack = rounded ? 0.34 : 0.14;
            for (int a = 0; a <= 16; a++) {
                double left = a / 16.0;
                if (Math.abs(leftWhite - left) > slack) {
                    continue;
                }
                for (int b = 0; b <= 16; b++) {
                    double pitch = (ink.length - b / 16.0 - left) / (codes.length - 1);
                    if (pitch < MIN_PITCH || pitch > MAX_PITCH || Math.abs(rightWhite - b / 16.0) > slack) {
                        continue;
                    }
                    double ceiling = Math.min(ink.length * MAX_MEAN_LOSS, error) + MIN_GAP;
                    if (accumulate(half, codes, reverse, rounded, left, pitch, ceiling)) {
                        choose(half, codes[0].length, reverse, ceiling);
                    }
                }
            }
        }

        private boolean accumulate(int half, byte[][] codes, boolean reverse, boolean rounded,
                                   double left, double pitch, double ceiling) {
            Arrays.fill(loss, 0);
            int guards = 2 * half;
            int modules = codes.length - 1;
            int previous = guards;
            int count = 1;
            double lowerBound = 0;
            for (int p = 0; p < ink.length; p++) {
                int edge = Math.max(0, Math.min(modules, (int) Math.floor((p - left) / pitch) + 1));
                double fraction = Math.max(0, Math.min(1, left + edge * pitch - p));
                int part = partOf(fraction > 0.5 ? edge - 1 : edge, half);
                if (part != previous) {
                    // Once a digit ends, even its best possible pattern contributes
                    // this much loss. Most unrelated rows fail after a few digits.
                    if (previous != guards) {
                        int base = previous * PATTERNS;
                        double min = loss[base];
                        for (int i = 1; i < count; i++) {
                            min = Math.min(min, loss[base + i]);
                        }
                        lowerBound += min;
                    }
                    if (lowerBound + loss[guards * PATTERNS] > ceiling) {
                        return false;
                    }
                    previous = part;
                    count = part == guards ? 1 : part < half ? codes[0].length : 10;
                }
                double sample = ink[reverse ? ink.length - 1 - p : p];
                int base = part * PATTERNS;
                if (fraction + pitch < 1 && edge < modules) {
                    // Just below one pixel per module, two edges can land in one pixel.
                    double tail = 1 - fraction - pitch;
                    for (int i = 0; i < count; i++) {
                        int pair = codes[edge][i];
                        int last = codes[edge + 1][i] & 1;
                        double dark = (pair >> 1) * coverage(fraction, rounded) + last * coverage(tail, rounded);
                        if ((pair & 1) != 0) {
                            dark = rounded ? 1 : dark + pitch;
                        }
                        loss[base + i] += square(sample - dark);
                    }
                } else {
                    costs[0] = square(sample);
                    costs[1] = square(sample - coverage(1 - fraction, rounded));
                    costs[2] = square(sample - coverage(fraction, rounded));
                    costs[3] = square(sample - 1);
                    for (int i = 0; i < count; i++) {
                        loss[base + i] += costs[codes[edge][i]];
                    }
                }
            }
            return loss[guards * PATTERNS] <= ceiling;
        }

        private void choose(int half, int leftCount, boolean reverse, double ceiling) {
            double total = loss[2 * half * PATTERNS];
            double gap = Double.POSITIVE_INFINITY;
            int parity = 0;
            digits.setLength(0);
            for (int n = 0; n < 2 * half; n++) {
                double best = Double.POSITIVE_INFINITY;
                double next = Double.POSITIVE_INFINITY;
                int pick = 0;
                for (int i = 0; i < (n < half ? leftCount : 10); i++) {
                    double value = loss[n * PATTERNS + i];
                    if (value < best) {
                        next = best;
                        best = value;
                        pick = i;
                    } else {
                        next = Math.min(next, value);
                    }
                }
                total += best;
                if (total > ceiling) {
                    return;
                }
                gap = Math.min(gap, next - best);
                if (n < half) {
                    parity = 2 * parity + pick / 10;
                }
                digits.append(pick % 10);
            }
            if (half == 6) {
                int lead = UpcEanDecoder.leadingDigit(parity);
                // Invalid parity must still compete. Reject it if it wins.
                digits.insert(0, lead < 0 ? '?' : (char) ('0' + lead));
            }
            boolean different = text == null || !text.contentEquals(digits);
            if (total < error) {
                if (different) {
                    second = error;
                    text = digits.toString();
                }
                error = total;
                reversed = reverse;
            } else if (different) {
                second = Math.min(second, total);
            }
            // Also guard against a tied digit within this very same placement.
            second = Math.min(second, total + gap);
        }
    }

    private static int partOf(int module, int half) {
        int middle = 3 + half * 7;
        if (module >= 3 && module < middle) {
            return (module - 3) / 7;
        }
        int right = module - middle - 5;
        return right >= 0 && right < half * 7 ? half + right / 7 : 2 * half;
    }

    private static double coverage(double fraction, boolean rounded) {
        return rounded ? Math.ceil(fraction * 4 - 1e-8) / 4 : fraction;
    }

    private static double square(double value) {
        return value * value;
    }
}
