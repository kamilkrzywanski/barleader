/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import static io.github.kamilkrzywanski.barleader.locate.dm.GridPattern.QUIET;

/**
 * Takes the blur out of the modules of a symbol, whose {@link GridPattern} tells how some, about a fifth of a small
 * QR Code and fewer of a large one, should look. {@link #sharpened} is the linear filter that puts those right,
 * {@link #unblurred} the modules that, blurred, give back what was seen; both work on one value a module, so
 * they cost the same however large the photo is.
 */
final class GridUnblur {
    private static final double SHARPEN_RIDGE = 0.02;
    private static final double BLUR_RIDGE = 0.005;
    /** How much a module the last round decided counts beside a known one. */
    private static final double DECIDED = 0.7;
    /** How many times the blur is fitted and the modules take their values, and the passes over them each time. */
    private static final int ROUNDS = 4;
    private static final int SWEEPS = 20;

    private GridUnblur() {
    }

    /** How much darker each module is than the mean of those around it, by their contrast, as row and column with the quiet zone. */
    static final class Darkness {
        /** The gray added to the contrast, so that the noise of a blank part stays small. */
        private static final double NOISE = 3;
        final double[][] dark;
        private final double[][] mean;
        private final double[][] contrast;

        /** {@code gray} of each module against those out to {@code reach} modules each way. */
        Darkness(double[][] gray, int reach) {
            int n = gray.length;
            int m = gray[0].length;
            dark = new double[n][m];
            mean = new double[n][m];
            contrast = new double[n][m];
            double[][] sum = new double[n + 1][m + 1];
            double[][] square = new double[n + 1][m + 1];
            for (int y = 0; y < n; y++) {
                for (int x = 0; x < m; x++) {
                    double value = gray[y][x];
                    sum[y + 1][x + 1] = value + sum[y][x + 1] + sum[y + 1][x] - sum[y][x];
                    square[y + 1][x + 1] = value * value + square[y][x + 1] + square[y + 1][x] - square[y][x];
                }
            }
            for (int y = 0; y < n; y++) {
                int y0 = Math.max(0, y - reach);
                int y1 = Math.min(n, y + reach + 1);
                for (int x = 0; x < m; x++) {
                    int x0 = Math.max(0, x - reach);
                    int x1 = Math.min(m, x + reach + 1);
                    double count = (y1 - y0) * (x1 - x0);
                    double middle = (sum[y1][x1] - sum[y0][x1] - sum[y1][x0] + sum[y0][x0]) / count;
                    double variance = (square[y1][x1] - square[y0][x1] - square[y1][x0] + square[y0][x0]) / count - middle * middle;
                    mean[y][x] = middle;
                    contrast[y][x] = Math.sqrt(Math.max(0, variance)) + NOISE;
                    dark[y][x] = of(gray[y][x], x, y);
                }
            }
        }

        /** The darkness of {@code gray} in the light around module {@code x}, {@code y}. */
        double of(double gray, int x, int y) {
            return (mean[y][x] - gray) / contrast[y][x];
        }
    }

    /**
     * {@code dark} through the filter over the modules out to {@code size} each way that brings the {@code known}
     * modules, and with less weight the others as {@code guess} has them when it is not null, nearest to 1 for a dark
     * and -1 for a light one. Null when they do not fix one.
     */
    static double[][] sharpened(double[][] dark, int[][] known, double[][] guess, int size) {
        int n = dark.length;
        int m = dark[0].length;
        int side = 2 * size + 1;
        int terms = side * side + 1;
        double[][] a = new double[terms][terms + 1];
        double[] around = new double[terms];
        for (int y = size; y < n - size; y++) {
            for (int x = size; x < m - size; x++) {
                double want = known[y][x];
                double weight = 1;
                if (want == 0) {
                    if (guess == null) {
                        continue;
                    }
                    want = Math.signum(guess[y][x]);
                    weight = DECIDED * Math.min(1, Math.abs(guess[y][x]));
                }
                around(around, dark, x, y, size);
                add(a, around, want, weight);
            }
        }
        double trace = 0;
        for (int i = 0; i < terms; i++) {
            trace += a[i][i];
        }
        double[] filter = solve(a, SHARPEN_RIDGE * trace / terms);
        if (filter == null) {
            return null;
        }
        double[][] out = new double[n][m];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < m; x++) {
                around(around, dark, x, y, size);
                out[y][x] = dot(filter, around);
            }
        }
        return out;
    }

    /**
     * The modules, 1 and -1, that come nearest to {@code dark} once all are blurred alike over those out to
     * {@code size} each way. The blur is first fitted to the modules whose whole surroundings are {@code known}, those
     * of the finder patterns, or with {@code guess} where they are too few. In turns the modules then take the values
     * from -1 to 1 that, blurred, come nearest, and the blur is fitted to all of them. Changing colours one by one
     * instead leaves half of the wrong modules wrong. Null when no blur fits.
     */
    static double[][] unblurred(double[][] dark, int[][] known, double[][] guess, int size) {
        int n = dark.length;
        int m = dark[0].length;
        int terms = (2 * size + 1) * (2 * size + 1) + 1;
        double[][] modules = new double[n][m];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < m; x++) {
                modules[y][x] = known[y][x] != 0 ? known[y][x] : Math.max(-1, Math.min(1, guess[y][x]));
            }
        }
        double[] blur = fitted(dark, modules, surrounded(known, size), terms, size);
        for (int round = 0; round < ROUNDS; round++) {
            if (blur == null) {
                return null;
            }
            settle(dark, modules, known, blur, size);
            blur = round == ROUNDS - 1 ? blur : fitted(dark, modules, null, terms, size);
        }
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < m; x++) {
                modules[y][x] = modules[y][x] > 0 ? 1 : -1;
            }
        }
        return modules;
    }

    /** Whether a module and all out to {@code size} each way are known, as row and column; null when they are too few to fit a blur to. */
    private static boolean[][] surrounded(int[][] known, int size) {
        int n = known.length;
        int m = known[0].length;
        boolean[][] out = new boolean[n][m];
        int count = 0;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < m; x++) {
                boolean all = true;
                for (int j = Math.max(0, y - size); all && j <= Math.min(n - 1, y + size); j++) {
                    for (int i = Math.max(0, x - size); i <= Math.min(m - 1, x + size); i++) {
                        all &= known[j][i] != 0;
                    }
                }
                out[y][x] = all;
                count += all ? 1 : 0;
            }
        }
        return count >= 4 * (2 * size + 1) * (2 * size + 1) ? out : null;
    }

    /** The blur that takes {@code modules} nearest to {@code dark}, over those {@code at} alone when it is not null. */
    private static double[] fitted(double[][] dark, double[][] modules, boolean[][] at, int terms, int size) {
        int n = dark.length;
        int m = dark[0].length;
        double[][] a = new double[terms][terms + 1];
        double[] around = new double[terms];
        int count = 0;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < m; x++) {
                if (at == null || at[y][x]) {
                    around(around, modules, x, y, size);
                    add(a, around, dark[y][x], 1);
                    count++;
                }
            }
        }
        return solve(a, BLUR_RIDGE * count);
    }

    /** Moves the modules not {@code known}, one after another, to the values from -1 to 1 that {@code blur} takes nearest to {@code dark}. */
    private static void settle(double[][] dark, double[][] modules, int[][] known, double[] blur, int size) {
        int n = modules.length;
        int m = modules[0].length;
        int side = 2 * size + 1;
        double[] around = new double[blur.length];
        double[][] off = new double[n][m];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < m; x++) {
                around(around, modules, x, y, size);
                off[y][x] = dot(blur, around) - dark[y][x];
            }
        }
        double square = 1e-9;
        for (int i = 0; i < blur.length - 1; i++) {
            square += blur[i] * blur[i];
        }
        for (int sweep = 0; sweep < SWEEPS; sweep++) {
            for (int y = QUIET; y < n - QUIET; y++) {
                for (int x = QUIET; x < m - QUIET; x++) {
                    if (known[y][x] != 0) {
                        continue;
                    }
                    double with = 0;
                    for (int j = -size; j <= size; j++) {
                        for (int i = -size; i <= size; i++) {
                            with += off[y + j][x + i] * blur[(size - j) * side + size - i];
                        }
                    }
                    double to = Math.max(-1, Math.min(1, modules[y][x] - with / square));
                    double step = to - modules[y][x];
                    if (step == 0) {
                        continue;
                    }
                    modules[y][x] = to;
                    for (int j = -size; j <= size; j++) {
                        for (int i = -size; i <= size; i++) {
                            off[y + j][x + i] += step * blur[(size - j) * side + size - i];
                        }
                    }
                }
            }
        }
    }

    /** {@code values} around {@code x}, {@code y}, row by row, and 1 for the constant; past the edge those of the edge. */
    private static void around(double[] out, double[][] values, int x, int y, int size) {
        int n = values.length;
        int m = values[0].length;
        int at = 0;
        for (int j = y - size; j <= y + size; j++) {
            double[] row = values[Math.max(0, Math.min(n - 1, j))];
            for (int i = x - size; i <= x + size; i++) {
                out[at++] = row[Math.max(0, Math.min(m - 1, i))];
            }
        }
        out[at] = 1;
    }

    private static double dot(double[] a, double[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i++) {
            sum += a[i] * b[i];
        }
        return sum;
    }

    /** Adds one equation to the upper half of the normal equations {@code a}. */
    private static void add(double[][] a, double[] terms, double value, double weight) {
        int n = terms.length;
        for (int p = 0; p < n; p++) {
            double by = weight * terms[p];
            double[] row = a[p];
            for (int q = p; q < n; q++) {
                row[q] += by * terms[q];
            }
            row[n] += by * value;
        }
    }

    private static double[] solve(double[][] a, double ridge) {
        for (int p = 0; p < a.length; p++) {
            a[p][p] += ridge;
            for (int q = 0; q < p; q++) {
                a[p][q] = a[q][p];
            }
        }
        return DmGeometry.solve(a);
    }
}
