/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import java.util.function.BooleanSupplier;

import static io.github.kamilkrzywanski.barleader.decode.MaxiLocator.HEIGHT;

/** Estimate an affine hexagonal grid from three peaks of the spatial spectrum. */
final class MaxiFrequency {
    private static final double TAU = 2 * Math.PI;
    private record Peak(double x, double y, double power, double phase) {}

    MaxiLocator.Grid fit(boolean interiors, BooleanSupplier expired) {
        sample(interiors);
        Peak b = peak(90, 30, expired);
        if (b == null) {
            return null;
        }
        double dir = Math.toDegrees(Math.atan2(b.y, b.x));
        Peak a = peak(dir - 120, 9, expired);
        Peak c = peak(dir - 60, 9, expired);
        if (a == null || c == null || Math.hypot(a.x + b.x - c.x, a.y + b.y - c.y) > 0.055) {
            return null;
        }
        return grid(a, b, c);
    }

    // Work in units of estimated pitch. The three peaks are separated by 60 degrees.
    private static final int HALF = 52;
    private static final int SIZE = 2 * HALF + 1;
    private static final double STEP = 0.25;
    private final double[] cs = new double[SIZE], sn = new double[SIZE];
    private final int[][] black = new int[SIZE][SIZE + 1];
    private final double pitch;
    private final MaxiLocator.Eye eye;
    private final MaxiLocator.Plane image;

    MaxiFrequency(MaxiLocator.Plane image, MaxiLocator.Eye eye) {
        this.image = image;
        this.eye = eye;
        pitch = eye.radius() / 4.42;
    }

    private void sample(boolean interiors) {
        for (int y = -HALF; y <= HALF; y++) {
            int[] line = black[y + HALF];
            int k = 0;
            for (int x = -HALF; x <= HALF; x++) {
                int r = x * x + y * y;
                if (r < 19 * 19 || r > HALF * HALF) {
                    continue;
                }
                // Touching hexagons can tile the plane with almost no
                // periodic contrast. Sample their interiors to recover it.
                double u = eye.x() + x * STEP * pitch;
                double v = eye.y() + y * STEP * pitch;
                double margin = 0.15 * pitch;
                if (image.at(u, v) && (!interiors || image.at(u + margin, v) && image.at(u - margin, v)
                        && image.at(u, v + margin) && image.at(u, v - margin))) {
                    line[k++] = x + HALF;
                }
            }
            line[k] = -1;
        }
    }

    // Store only dark samples outside the bullseye and reuse horizontal
    // sine and cosine values across rows at the same frequency.
    private Peak measure(double fx, double fy) {
        for (int x = 0; x < SIZE; x++) {
            double a = TAU * (x - HALF) * STEP * fx;
            cs[x] = Math.cos(a);
            sn[x] = Math.sin(a);
        }
        double re = 0, im = 0;
        for (int y = 0; y < SIZE; y++) {
            double u = 0, v = 0;
            for (int x : black[y]) {
                if (x < 0) {
                    break;
                }
                u += cs[x];
                v += sn[x];
            }
            double a = TAU * (y - HALF) * STEP * fy;
            double c = Math.cos(a), s = Math.sin(a);
            re += u * c - v * s;
            im += v * c + u * s;
        }
        return new Peak(fx, fy, re * re + im * im, Math.atan2(im, re) / TAU);
    }

    private Peak peak(double dir, double span, BooleanSupplier expired) {
        Peak best = null;
        for (double a = dir - span; a <= dir + span + 0.001; a += 1.5) {
            if (expired.getAsBoolean()) {
                return null;
            }
            double t = Math.toRadians(a);
            for (double f = 0.96; f < 1.38; f += 0.026) {
                Peak p = measure(f * Math.cos(t), f * Math.sin(t));
                if (best == null || p.power > best.power) {
                    best = p;
                }
            }
        }
        for (double step : new double[] {.012, .006, .003, .0015, .00075}) {
            Peak b = best;
            for (int i = -1; i <= 1; i++) {
                for (int j = -1; j <= 1; j++) {
                    Peak p = measure(b.x + step * i, b.y + step * j);
                    if (p.power > best.power) {
                        best = p;
                    }
                }
            }
        }
        return best;
    }

    private MaxiLocator.Grid grid(Peak a, Peak b, Peak c) {
        // a = (1, -1/2), b = (0,1), c = (1,1/2) in row and column coordinates.
        double x = (a.x + c.x) / 2, y = (a.y + c.y) / 2;
        double u = (2 * b.x + c.x - a.x) / 3, v = (2 * b.y + c.y - a.y) / 3;
        double phase = c.phase - a.phase - b.phase;
        double pc = c.phase - Math.rint(phase);
        double h = (pc + a.phase) / 2, k = (2 * b.phase + pc - a.phase) / 3;
        // Invert the two reciprocal axes. The phases fix the origin up
        // to an integer shift, which the shared module sampler resolves.
        double det = x * v - y * u;
        if (Math.abs(det) < 1e-8) {
            return null;
        }
        double mul = pitch / det;
        return new MaxiLocator.Grid(eye.x() + mul * (h * v - y * k), eye.y() + mul * (x * k - h * u),
                mul * v, -mul * u, -mul * y / HEIGHT, mul * x / HEIGHT, 0, 0);
    }
}
