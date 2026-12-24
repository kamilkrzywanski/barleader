/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.image.Homography;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import static io.github.kamilkrzywanski.barleader.decode.MaxiLocator.HEIGHT;

/** Fit the perspective transform from the centroids of separate dark modules. */
final class MaxiPerspective {
    private static final double STEP = Math.PI / 3;

    private MaxiPerspective() {
    }

    private record Dot(double x, double y) {}

    private record Pair(Dot p, Dot q, double angle) {}

    private static List<Dot> dots(MaxiLocator.Plane image, MaxiLocator.Eye eye, BooleanSupplier expired) {
        double pitch = eye.radius() / 4.4;
        // Bound the flood-fill buffers even for large symbols. The window
        // covers the diagonal of the symbol plus a light sentinel border.
        int stride = Math.max(1, (int)(pitch / 7));
        double scale = pitch / stride;
        int n = (int) Math.ceil(21 * scale), w = 2 * n + 1;
        int[] queue = new int[w * w];
        boolean[] full = new boolean[w * w];
        double cx = Math.round(eye.x()), cy = Math.round(eye.y());
        for (int y = 1; y < w - 1; y++) {
            if ((y & 31) == 0 && expired.getAsBoolean()) {
                return List.of();
            }
            for (int x = 1; x < w - 1; x++) {
                full[x + y * w] = image.at(cx + (x - n) * stride, cy + (y - n) * stride);
            }
        }
        List<Dot> list = new ArrayList<>();
        int[] dirs = {-1, 1, -w, w};
        for (int i = w; i < full.length - w; i++) {
            if (!full[i]) {
                continue;
            }
            int k = 1;
            queue[0] = i;
            full[i] = false;
            long sx = 0, sy = 0;
            for (int j = 0; j < k; j++) {
                int p = queue[j];
                sx += p % w;
                sy += p / w;
                for (int d : dirs) {
                    if (full[p + d]) {
                        queue[k++] = p + d;
                        full[p + d] = false;
                    }
                }
            }
            if (k < scale * scale * 0.14 || k > scale * scale * 0.97) {
                continue;
            }
            double x = (sx / (double) k - n) / scale + (cx - eye.x()) / pitch;
            double y = (sy / (double) k - n) / scale + (cy - eye.y()) / pitch;
            double distance = Math.hypot(x, y);
            if (distance > 4.65 && distance < 20.8) {
                list.add(new Dot(x, y));
                if (list.size() > 900) {
                    return List.of();
                }
            }
        }
        return list;
    }

    // Accumulate the normal equations without allocating a row per constraint.
    private static final class Fit {
        private final double[][] matrix = new double[8][9];
        private final double[] eq = new double[9];

        void add(double a, double b, double c, double d, double e, double f, double g, double h, double rhs) {
            eq[0] = a;
            eq[1] = b;
            eq[2] = c;
            eq[3] = d;
            eq[4] = e;
            eq[5] = f;
            eq[6] = g;
            eq[7] = h;
            eq[8] = rhs;
            for (int i = 0; i < 8; i++) {
                for (int j = 0; j < 9; j++) {
                    matrix[i][j] += eq[i] * eq[j];
                }
            }
        }
    }

    private static double get(double[] m, Dot p, int i) {
        return (m[i] * p.x + m[i + 1] * p.y + m[i + 2]) / (1 + m[6] * p.x + m[7] * p.y);
    }

    private static double[] estimate(List<Dot> dots, BooleanSupplier expired) {
        // Neighbours occur in six directions. Multiplying angles by six
        // lets all of them vote for the same underlying rotation.
        List<Pair> pairs = new ArrayList<>();
        double ca = 0, sa = 0;
        for (int i = 0; i < dots.size(); i++) {
            if ((i & 31) == 0 && expired.getAsBoolean()) {
                return null;
            }
            for (int j = 0; j < i; j++) {
                Dot p = dots.get(i), q = dots.get(j);
                double dx = q.x - p.x, dy = q.y - p.y, dist = Math.hypot(dx, dy);
                if (dist < 0.78 || dist > 1.24) {
                    continue;
                }
                double angle = Math.atan2(dy, dx);
                pairs.add(new Pair(p, q, angle));
                ca += Math.cos(6 * angle);
                sa += Math.sin(6 * angle);
            }
        }
        if (pairs.size() < 25) {
            return null;
        }
        double angle = Math.atan2(sa, ca) / 6;
        double a = Math.cos(angle), b = Math.sin(angle);
        double[] m = {a, b, 0, -b, a, 0, 0, 0};
        // Fit local unit steps first, keeping the ring centre as origin.
        for (int step = 0; step < 6; step++) {
            if (expired.getAsBoolean()) {
                return null;
            }
            Fit fit = new Fit();
            for (Pair t : pairs) {
                Dot p = t.p, q = t.q;
                double theta = Math.rint((t.angle - angle) / STEP) * STEP;
                double du = Math.cos(theta), dv = Math.sin(theta);
                double u = get(m, p, 0), v = get(m, p, 3);
                if (Math.hypot(get(m, q, 0) - u - du, get(m, q, 3) - v - dv) > (step == 0 ? 0.32 : 0.18)) {
                    continue;
                }
                double dx = q.x - p.x, dy = q.y - p.y;
                fit.add(dx, dy, 0, 0, 0, 0, -u * dx - du * q.x, -u * dy - du * q.y, du);
                fit.add(0, 0, 0, dx, dy, 0, -v * dx - dv * q.x, -v * dy - dv * q.y, dv);
            }
            fit.add(0, 0, 1, 0, 0, 0, 0, 0, 0);
            fit.add(0, 0, 0, 0, 0, 1, 0, 0, 0);
            m = Homography.solve(fit.matrix);
            if (m == null) {
                return null;
            }
        }
        // Estimate the fractional origin from circular means in skew
        // coordinates before rounding points onto the staggered rows.
        double sx = 0, sy = 0, cx = 0, cy = 0;
        for (Dot p : dots) {
            double v = get(m, p, 3) / HEIGHT, u = get(m, p, 0) - 0.5 * v;
            sx += Math.sin(2 * Math.PI * u);
            cx += Math.cos(2 * Math.PI * u);
            sy += Math.sin(2 * Math.PI * v);
            cy += Math.cos(2 * Math.PI * v);
        }
        double v0 = -Math.atan2(sy, cy) / (2 * Math.PI);
        m[2] = -Math.atan2(sx, cx) / (2 * Math.PI) + 0.5 * v0;
        m[5] = v0 * HEIGHT;
        for (int step = 0; step < 8; step++) {
            if (expired.getAsBoolean()) {
                return null;
            }
            Fit fit = new Fit();
            for (Dot p : dots) {
                double v = Math.rint(get(m, p, 3) / HEIGHT);
                double u = Math.rint(get(m, p, 0) - 0.5 * v) + 0.5 * v;
                v *= HEIGHT;
                if (Math.hypot(get(m, p, 0) - u, get(m, p, 3) - v) > (step < 4 ? 0.45 : 0.22)) {
                    continue;
                }
                fit.add(p.x, p.y, 1, 0, 0, 0, -u * p.x, -u * p.y, u);
                fit.add(0, 0, 0, p.x, p.y, 1, -v * p.x, -v * p.y, v);
            }
            m = Homography.solve(fit.matrix);
            if (m == null) {
                return null;
            }
        }
        return m;
    }

    static MaxiLocator.Grid fit(MaxiLocator.Plane image, MaxiLocator.Eye eye, BooleanSupplier expired) {
        var dots = dots(image, eye, expired);
        if (dots.size() < 60) {
            return null;
        }
        double[] m = estimate(dots, expired);
        if (m == null) {
            return null;
        }
        // Invert the image-to-lattice homography once. Restore the translation
        // and scale removed before fitting the centroids.
        double det = m[0] * m[4] - m[1] * m[3];
        if (Math.abs(det) < 1e-8) {
            return null;
        }
        double gx = (m[3] * m[7] - m[4] * m[6]) / det;
        double gy = (m[1] * m[6] - m[0] * m[7]) / det;
        double scale = eye.radius() / 4.4 / det;
        return new MaxiLocator.Grid(
                eye.x() + scale * (m[1] * m[5] - m[2] * m[4]),
                eye.y() + scale * (m[2] * m[3] - m[0] * m[5]),
                eye.x() * gx + scale * (m[4] - m[5] * m[7]),
                eye.y() * gx + scale * (m[5] * m[6] - m[3]),
                eye.x() * gy + scale * (m[2] * m[7] - m[1]),
                eye.y() * gy + scale * (m[0] - m[2] * m[6]), gx, gy);
    }
}
