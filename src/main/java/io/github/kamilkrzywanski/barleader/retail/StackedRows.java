/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.retail;

import io.github.kamilkrzywanski.barleader.decode.EanHalves;
import io.github.kamilkrzywanski.barleader.decode.SourceCheck;
import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.util.Arrays;

/** Combine unthresholded samples across a nearly horizontal retail symbol with local damage. */
public final class StackedRows {
    private static final int ROWS = 7;

    private StackedRows() {
    }

    /** Require two disjoint sets of rows to give the same digits, direction and position. */
    public static EanHalves.Found read(GrayU8 image) {
        if (image.width < 110 || image.width > 512 || image.height < 28) {
            return null;
        }
        float[] profile = new float[image.width];
        int[] values = new int[ROWS];
        int[] histogram = new int[256];
        EanHalves.Found previous = null;
        // Keep a majority inside a short bar band even on a tall frame.
        int step = Math.min(11, Math.max(2, image.height / (2 * ROWS)));
        int start = (image.height - step * (ROWS - 1)) / 2;
        for (int pass = 0; pass < 2; pass++) {
            int first = start + pass * (step / 2);
            Arrays.fill(histogram, 0);
            for (int x = 0; x < image.width; x++) {
                for (int i = 0; i < ROWS; i++) {
                    values[i] = image.get(x, first + i * step);
                }
                Arrays.sort(values);
                int median = values[ROWS / 2];
                histogram[median]++;
                profile[x] = median;
            }
            if (!normalize(profile, histogram)) {
                return null;
            }
            EanModules.Trace trace = new EanModules.Trace();
            EanModules.Read fit = EanModules.decode(profile, profile.length, trace);
            if (fit == null || !trace.rejected.isEmpty()) {
                return null;
            }
            double left = fit.reversed() ? image.width - 1 - fit.right() : fit.left();
            double right = fit.reversed() ? image.width - 1 - fit.left() : fit.right();
            String digits = text(fit);
            if (previous != null && (!previous.text().equals(digits) || previous.upsideDown() != fit.reversed()
                    || Math.abs(previous.left() - left) > 2 || Math.abs(previous.right() - right) > 2)) {
                return null;
            }
            // Blur can shift the same edge in both interleaved profiles. Compare
            // each full profile with a rendering of the proposed 95 modules.
            if (!SourceCheck.agreesProfile(profile, left, right, digits)) {
                return null;
            }
            previous = new EanHalves.Found(digits, left, right, first + step * (ROWS / 2), fit.reversed());
        }
        // Interleaving alone cannot protect against aligned labels stacked
        // above one another. A complete, different row vetoes the composite.
        for (int pass = 0; pass < 2; pass++) {
            for (int i = 0; i < ROWS; i++) {
                int y = start + pass * (step / 2) + i * step;
                Arrays.fill(histogram, 0);
                for (int x = 0; x < image.width; x++) {
                    int value = image.get(x, y);
                    histogram[value]++;
                    profile[x] = value;
                }
                if (!normalize(profile, histogram)) {
                    continue;
                }
                var individual = EanModules.decode(profile, profile.length, new EanModules.Trace());
                if (individual != null && !previous.text().equals(text(individual))) {
                    return null;
                }
            }
        }
        return previous;
    }

    private static String text(EanModules.Read fit) {
        StringBuilder digits = new StringBuilder(13);
        for (int digit : fit.digits()) {
            digits.append(digit);
        }
        return digits.toString();
    }

    private static boolean normalize(float[] profile, int[] histogram) {
        int ink = percentile(histogram, profile.length / 20);
        int paper = percentile(histogram, profile.length * 19 / 20);
        if (paper - ink < 40) {
            return false;
        }
        for (int x = 0; x < profile.length; x++) {
            profile[x] = Math.max(0, Math.min(1, (paper - profile[x]) / (paper - ink)));
        }
        return true;
    }

    private static int percentile(int[] histogram, int rank) {
        for (int i = 0; i < histogram.length; i++) {
            rank -= histogram[i];
            if (rank < 0) {
                return i;
            }
        }
        throw new AssertionError();
    }
}
