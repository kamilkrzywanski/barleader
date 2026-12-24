/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Find the central rings, then sample the surrounding hexagonal lattice. */
public final class MaxiLocator {
    static final double HEIGHT = Math.sqrt(0.75);
    private static final int MAX_EYES = 3;
    private static final int[] TURNS = {0, 1, -1, 2, -2, 3};
    private static final double[] COLUMNS = {14, 14.5, 15, 13.5};
    private static final double[] ROWS = {16, 15, 17};

    private MaxiLocator() {
    }

    record Eye(double x, double y, double radius, int quality) {
    }

    /** Access thresholded pixels directly, including on subimages. */
    record Plane(GrayU8 gray, int threshold, boolean inverted) {
        boolean dark(int x, int y) {
            int sample = gray.get(x, y);
            return inverted ? sample > threshold : sample < threshold;
        }

        boolean at(double x, double y) {
            return x >= -0.5 && y >= -0.5 && x < gray.width - 0.5 && y < gray.height - 0.5
                    && dark((int) (x + 0.5), (int) (y + 0.5));
        }
    }

    /** Project from the lattice in horizontal pitches to pixel coordinates. */
    record Grid(double x, double y, double ux, double uy, double vx, double vy, double gx, double gy) {
        ImagePoint point(double u, double v) {
            double weight = 1 + gx * u + gy * v;
            return new ImagePoint((x + ux * u + vx * v) / weight, (y + uy * u + vy * v) / weight);
        }

        boolean sample(Plane image, double u, double v) {
            double weight = 1 + gx * u + gy * v;
            return image.at((x + ux * u + vx * v) / weight, (y + uy * u + vy * v) / weight);
        }
    }

    public static boolean supported(GrayU8 image) {
        return image.width >= 90 && image.height >= 90 && (long) image.width * image.height <= 2_000_000;
    }

    public static List<BarcodeHit> detect(GrayU8 image, boolean all, BooleanSupplier expired) {
        if (!supported(image)) {
            return List.of();
        }
        Plane plane = threshold(image, expired);
        if (plane == null) {
            return List.of();
        }
        List<BarcodeHit> hits = new ArrayList<>();
        for (Eye eye : eyes(plane, expired)) {
            if (expired.getAsBoolean()) {
                break;
            }
            Grid grid = MaxiPerspective.fit(plane, eye, expired);
            BarcodeHit result = decode(plane, grid, expired);
            // Touching modules do not give enough separate centroids. Use
            // the repetition of the ink instead, only on the remaining misses.
            if (result == null && !expired.getAsBoolean()) {
                MaxiFrequency frequency = new MaxiFrequency(plane, eye);
                result = decode(plane, frequency.fit(false, expired), expired);
                if (result == null && !expired.getAsBoolean()) {
                    // Keeping only interiors fixed 5 more of 270 rotated
                    // sheets, but lost 11 if used as the only spectral pass.
                    result = decode(plane, frequency.fit(true, expired), expired);
                }
            }
            if (result != null && !expired.getAsBoolean()) {
                hits.add(result);
                if (!all) {
                    break;
                }
            }
        }
        return hits;
    }

    private static Plane threshold(GrayU8 image, BooleanSupplier expired) {
        int[] hist = new int[256];
        for (int y = 0; y < image.height; y++) {
            if ((y & 31) == 0 && expired.getAsBoolean()) {
                return null;
            }
            for (int x = 0; x < image.width; x++) {
                hist[image.get(x, y)]++;
            }
        }
        // A small symbol on a sheet may supply less than 1% of the pixels.
        // Cap the trimmed tail only when the ordinary percentiles look flat.
        int pixels = image.width * image.height;
        int tail = pixels / 100;
        int low = percentile(hist, tail);
        int high = percentile(hist, pixels - tail + 1);
        if (high - low < 48 && tail > 1000) {
            low = percentile(hist, 1000);
            high = percentile(hist, pixels - 1000 + 1);
        }
        if (high - low < 48) {
            return null;
        }
        // Select light ink on a predominantly dark field without allocating
        // an inverted copy. Keep the threshold closer to the ink so adjacent
        // modules under blur stay separate.
        int offset = (high - low) / 3;
        boolean inverted = percentile(hist, 2 * pixels / 3) < low + offset;
        return new Plane(image, inverted ? high - offset : low + offset, inverted);
    }

    private static int percentile(int[] histogram, int rank) {
        for (int i = 0; i < histogram.length; i++) {
            rank -= histogram[i];
            if (rank <= 0) {
                return i;
            }
        }
        return 255;
    }

    // Eleven runs across the centre. The three dark rings each appear twice.
    private static List<Eye> eyes(Plane image, BooleanSupplier expired) {
        int w = image.gray.width, h = image.gray.height;
        int[] edges = new int[w + 1];
        List<Eye> found = new ArrayList<>();
        for (int y = 0; y < h; y++) {
            if ((y & 7) == 0 && expired.getAsBoolean()) {
                return List.of();
            }
            int count = 0;
            boolean previous = image.dark(0, y);
            for (int x = 1; x < w; x++) {
                boolean dark = image.dark(x, y);
                if (dark == previous) {
                    continue;
                }
                previous = dark;
                edges[++count] = x;
                if (dark || count < 11) {
                    continue;
                }
                double radius = (x - edges[count - 11]) * 0.5;
                if (radius < 12 || radius > 154 || 5 * radius > Math.min(w, h)) {
                    continue;
                }
                double cx = (edges[count - 6] + edges[count - 5] - 1) * 0.5;
                if (Math.abs(cx - x + radius + 0.5) <= radius * 0.14 && plausible(edges, count, radius)) {
                    checkRings(image, cx, y, radius, found);
                }
            }
        }
        return found;
    }

    private static boolean plausible(int[] edges, int count, double radius) {
        for (int i = 0; i < 11; i++) {
            int span = edges[count - i] - edges[count - i - 1];
            if (span < 0.075 * radius || span > (i == 5 ? 0.62 : 0.28) * radius) {
                return false;
            }
        }
        return true;
    }

    private static void checkRings(Plane image, double cx, int y, double radius, List<Eye> found) {
        int x = (int) Math.round(cx), top = y, bottom = y;
        while (top > 0 && !image.dark(x, top - 1) && y - top < radius * 0.42) {
            top--;
        }
        while (bottom + 1 < image.gray.height && !image.dark(x, bottom + 1) && bottom - y < radius * 0.42) {
            bottom++;
        }
        if (bottom - top > 0.55 * radius) {
            return;
        }
        double cy = (top + bottom) * 0.5;
        int score = 0;
        // Sample the middle of each of the five bands on 16 radii.
        for (int i = 0; i < 16; i++) {
            double dx = Math.cos(i * Math.PI / 8) * radius;
            double dy = Math.sin(i * Math.PI / 8) * radius;
            for (int band = 1; band <= 5; band++) {
                double offset = (band + 0.8) / 6.25;
                if (image.at(cx + dx * offset, cy + dy * offset) == (band % 2 == 1)) {
                    score++;
                }
            }
            if (score + 5 * (15 - i) < 61) {
                return;
            }
        }
        // Several neighbouring rows can cross the same central gap.
        for (int i = 0; i < found.size(); i++) {
            Eye earlier = found.get(i);
            if (Math.hypot(earlier.x - cx, earlier.y - cy) <= radius) {
                if (score <= earlier.quality) {
                    return;
                }
                found.remove(i);
                break;
            }
        }
        found.add(new Eye(cx, cy, radius, score));
        found.sort(Comparator.comparingInt(Eye::quality).reversed());
        if (found.size() > MAX_EYES) {
            found.remove(MAX_EYES);
        }
    }

    private static BarcodeHit decode(Plane image, Grid grid, BooleanSupplier expired) {
        if (grid == null || Math.hypot(grid.gx, grid.gy) * 24 >= 1) {
            return null;
        }
        // The lattice fixes orientation modulo 60 degrees. The rings hide
        // the centre, so test neighbouring origins as well as all six turns.
        boolean[][] modules = new boolean[33][30];
        for (int turn : TURNS) {
            double cos = Math.cos(turn * Math.PI / 3), sin = Math.sin(turn * Math.PI / 3);
            for (double column : COLUMNS) {
                for (double row : ROWS) {
                    if (expired.getAsBoolean()) {
                        return null;
                    }
                    for (int j = 0; j < modules.length; j++) {
                        double y = (j - row) * HEIGHT;
                        for (int i = 0; i < modules[j].length; i++) {
                            double x = i + 0.5 * (j & 1) - column;
                            modules[j][i] = grid.sample(image, x * cos - y * sin, y * cos + x * sin);
                        }
                    }
                    var result = MaxiCodeDecoder.readModules(modules);
                    if (result != null && !result.text.isEmpty()) {
                        return hit(image, grid, result, cos, sin, column, row);
                    }
                }
            }
        }
        return null;
    }

    private static BarcodeHit hit(Plane image, Grid grid, MaxiCodeDecoder.Message result,
                                  double cos, double sin, double column, double row) {
        List<ImagePoint> corners = new ArrayList<>(4);
        for (int i = 0; i < 4; i++) {
            double x = (i == 0 || i == 3 ? -0.5 : 29.5) - column;
            double y = ((i < 2 ? -0.5 : 32.5) - row) * HEIGHT;
            ImagePoint point = grid.point(x * cos - y * sin, y * cos + x * sin);
            if (!Double.isFinite(point.x()) || !Double.isFinite(point.y())
                    || point.x() < -image.gray.width * 0.1 || point.x() > image.gray.width * 1.1
                    || point.y() < -image.gray.height * 0.1 || point.y() > image.gray.height * 1.1) {
                return null;
            }
            corners.add(point);
        }
        ImagePoint a = corners.get(0), b = corners.get(1);
        double heading = Math.atan2(b.y() - a.y(), b.x() - a.x());
        int angle = Math.floorMod((int) Math.round(Math.toDegrees(heading)), 360);
        return new BarcodeHit(result.text, Symbology.MAXICODE, corners, angle,
                0.75, "maxicode-grid", null, "", result.details());
    }
}
