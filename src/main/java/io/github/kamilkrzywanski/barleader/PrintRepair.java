/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.GrayU8;

/** A single retry for a small, isolated Data Matrix after the fast pass missed. */
final class PrintRepair {
    private PrintRepair() {
    }

    static GrayU8 apply(GrayU8 image) {
        int w = image.width, h = image.height;
        if (w < 48 || h < 48 || w > 640 || h > 640) {
            return null;
        }
        int left = w, right = 0, top = h, bottom = 0, ink = 0, runs = 0;
        int[] counts = new int[256];
        int samples = 0;
        for (int y = 0; y < h; y += 3) {
            for (int x = 0; x < w; x += 3) {
                counts[image.get(x, y)]++;
                samples++;
            }
        }
        // Trim the outer 0.5% so that a few specks cannot set the threshold.
        int low = 0, high = 255, below = 0, above = 0;
        while (below + counts[low] <= samples / 200) {
            below += counts[low++];
        }
        while (above + counts[high] <= samples / 200) {
            above += counts[high--];
        }
        if (high - low < 80) {
            return null;
        }
        int threshold = (low + high) / 2;
        // An isolated print should have a mostly light perimeter. Reject broad
        // gradients and photographic backgrounds before allocating any planes.
        int edge = 0;
        for (int x = 0; x < w; x++) {
            if (image.get(x, 0) < threshold) {
                edge++;
            }
            if (image.get(x, h - 1) < threshold) {
                edge++;
            }
        }
        for (int y = 0; y < h; y++) {
            if (image.get(0, y) < threshold) {
                edge++;
            }
            if (image.get(w - 1, y) < threshold) {
                edge++;
            }
        }
        if (edge * 8 > w + h) {
            return null;
        }
        int middle = 0;
        for (int y = 0; y < h; y++) {
            boolean prev = false;
            for (int x = 0; x < w; x++) {
                int value = image.get(x, y);
                if (Math.abs(value - threshold) * 8 < high - low) {
                    middle++;
                }
                boolean dark = value < threshold;
                if (dark) {
                    if (!prev) {
                        runs++;
                    }
                    ink++;
                    left = Math.min(left, x);
                    right = Math.max(right, x);
                    top = Math.min(top, y);
                    bottom = y;
                }
                prev = dark;
            }
        }
        if (middle * 6 > w * h) {
            return null;
        }
        int width = right - left + 1, height = bottom - top + 1;
        if (width < 32 || height < 32 || runs < 60 || width > 3 * height || height > 3 * width) {
            return null;
        }
        double density = (double) ink / (width * height);
        if (density < .025 || density > .92) {
            return null;
        }
        // Dense print suggests ink spread. Otherwise bridge thin gaps. For
        // dots the mean dark run length estimates the dot diameter in pixels.
        boolean shrink = density > .63;
        int radius = density < .31 ? Math.max(1, Math.min(5, Math.round(.57f * ink / runs))) : 1;
        return pass(pass(image, radius, shrink, true), radius, shrink, false);
    }

    private static GrayU8 pass(GrayU8 image, int radius, boolean shrink, boolean horizontal) {
        GrayU8 out = new GrayU8(image.width, image.height);
        for (int y = 0; y < image.height; y++) {
            for (int x = 0; x < image.width; x++) {
                int val = image.get(x, y);
                int p = horizontal ? x : y;
                int size = horizontal ? image.width : image.height;
                for (int i = Math.max(-p, -radius); i <= Math.min(size - 1 - p, radius); i++) {
                    int other = horizontal ? image.get(x + i, y) : image.get(x, y + i);
                    val = shrink ? Math.max(val, other) : Math.min(val, other);
                }
                out.set(x, y, val);
            }
        }
        return out;
    }
}
