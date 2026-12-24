/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.awt.image.BufferedImage;
import java.util.function.BooleanSupplier;

/** Recover edges with similar luminance by projecting onto B-G, G-R or R-B. */
final class Chroma {
    static final long MAX_PIXELS = 4_000_000L;

    /** ARGB samples from a Java image or a borrowed native buffer. */
    @FunctionalInterface
    interface Pixels {
        int argb(int x, int y);

        default void readRow(int y, int[] row) {
            for (int x = 0; x < row.length; x++) {
                row[x] = argb(x, y);
            }
        }
    }

    private Chroma() {
    }

    private static int difference(int rgb, int channel) {
        int first = (rgb >>> (8 * channel)) & 255;
        int second = (rgb >>> (8 * ((channel + 1) % 3))) & 255;
        return first - second;
    }

    static GrayU8 project(BufferedImage image, GrayU8 gray, BooleanSupplier expired) {
        if (image.getWidth() != gray.width || image.getHeight() != gray.height) {
            return null;
        }
        return project(new Pixels() {
            @Override
            public int argb(int x, int y) {
                return image.getRGB(x, y);
            }

            @Override
            public void readRow(int y, int[] row) {
                image.getRGB(0, y, row.length, 1, row, 0, row.length);
            }
        }, gray, expired);
    }

    static GrayU8 project(Pixels image, GrayU8 gray, BooleanSupplier expired) {
        int w = gray.width, h = gray.height;
        if (w < 24 || h < 24 || (long) w * h > MAX_PIXELS) {
            return null;
        }
        // Alternate horizontal and vertical pairs. Only opaque, nearly
        // equal-luma pairs with a large colour step vote for a channel.
        int[] votes = new int[3];
        int step = Math.max(2, Math.max(w, h) / 140);
        for (int y = step; y < h; y += step) {
            if (expired.getAsBoolean()) {
                return null;
            }
            boolean horizontal = y / step % 2 == 0;
            for (int x = step; x < w; x += step) {
                int u = horizontal ? x - step : x;
                int v = horizontal ? y : y - step;
                if (Math.abs(gray.get(x, y) - gray.get(u, v)) > 14) {
                    continue;
                }
                int a = image.argb(x, y), b = image.argb(u, v);
                if ((a >>> 24) != 255 || (b >>> 24) != 255) {
                    continue;
                }
                for (int k = 0; k < votes.length; k++) {
                    if (Math.abs(difference(a, k) - difference(b, k)) >= 70) {
                        votes[k]++;
                    }
                }
            }
        }
        int channel = votes[0] >= votes[1] ? 0 : 1;
        if (votes[2] > votes[channel]) {
            channel = 2;
        }
        if (votes[channel] < Math.max(20, w * h / step / step / 140)) {
            return null;
        }
        GrayU8 out = new GrayU8(w, h);
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            if (expired.getAsBoolean()) {
                return null;
            }
            image.readRow(y, row);
            for (int x = 0; x < w; x++) {
                int value = Math.max(0, Math.min(255, 128 + difference(row[x], channel)));
                // Treat transparency as white, just like the normal input.
                out.set(x, y, 255 - (255 - value) * (row[x] >>> 24) / 255);
            }
        }
        return out;
    }
}
