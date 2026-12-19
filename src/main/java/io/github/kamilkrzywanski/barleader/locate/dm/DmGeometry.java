/*
 * Copyright 2016 Nu-book Inc.
 * Copyright 2016 ZXing authors
 * Copyright 2020 Axel Waggershauser
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.image.BlackMatrix;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Geometry used by the zxing-cpp 3.1.1 Data Matrix detector
 * ({@code core/src/Point.h}, {@code RegressionLine.h}, {@code PerspectiveTransform.cpp},
 * {@code Quadrilateral.h}, {@code DMVersion.cpp}).
 */
final class DmGeometry {
    private DmGeometry() {
    }

    static final class P {
        double x;
        double y;

        P(double x, double y) {
            this.x = x;
            this.y = y;
        }

        P copy() {
            return new P(x, y);
        }

        void set(P other) {
            x = other.x;
            y = other.y;
        }

        static P add(P a, P b) {
            return new P(a.x + b.x, a.y + b.y);
        }

        static P sub(P a, P b) {
            return new P(a.x - b.x, a.y - b.y);
        }

        static P mul(P a, double s) {
            return new P(a.x * s, a.y * s);
        }

        static P mul(P a, P b) {
            return new P(a.x * b.x, a.y * b.y);
        }

        static P neg(P a) {
            return new P(-a.x, -a.y);
        }

        static double dot(P a, P b) {
            return a.x * b.x + a.y * b.y;
        }

        static double cross(P a, P b) {
            return a.x * b.y - b.x * a.y;
        }

        static double length(P p) {
            return Math.sqrt(dot(p, p));
        }

        static double distance(P a, P b) {
            return length(sub(a, b));
        }

        static double maxAbs(P p) {
            return Math.max(Math.abs(p.x), Math.abs(p.y));
        }

        static P normalized(P d) {
            double len = length(d);
            if (len == 0.0) {
                return new P(0, 0);
            }
            return new P(d.x / len, d.y / len);
        }

        /** Larger component becomes ±1. Matches {@code bresenhamDirection}. */
        static P bresenham(P d) {
            return bresenham(d.x, d.y);
        }

        /** {@link #bresenham(P)} of the vector ({@code x}, {@code y}). */
        static P bresenham(double x, double y) {
            double m = Math.max(Math.abs(x), Math.abs(y));
            if (m == 0.0) {
                return new P(0, 0);
            }
            return new P(x / m, y / m);
        }

        /** Keeps only the dominant axis. Ties keep the vertical component. */
        static P main(P d) {
            if (Math.abs(d.x) > Math.abs(d.y)) {
                return new P(d.x, 0);
            }
            return new P(0, d.y);
        }

        static P right(P d) {
            return new P(-d.y, d.x);
        }

        static P left(P d) {
            return new P(d.y, -d.x);
        }

        static P centered(P p) {
            return new P(Math.floor(p.x) + 0.5, Math.floor(p.y) + 0.5);
        }

        static P centered(int x, int y) {
            return new P(x + 0.5, y + 0.5);
        }

        static int trunc(double v) {
            return (int) v;
        }
    }

    /** Row-major black/white image. {@code true} is black, matching zxing-cpp {@code BitMatrix}. */
    static final class Bits {
        final int width;
        final int height;
        /** Words a row: 64 pixels a word. */
        final int stride;
        /**
         * Row-major, 64 pixels a word with the first pixel lowest, 1 for black; the bits past the width of a
         * row are 0. A bit a pixel and not a boolean: a frame of 20 megapixels takes 2.5 MB instead of 20, and a
         * read held several such matrices of the frame at once. Read directly by the walks of {@link DataMatrixDetector}.
         */
        final long[] words;

        Bits(int width, int height) {
            this.width = width;
            this.height = height;
            this.stride = (width + 63) >>> 6;
            this.words = new long[stride * height];
        }

        /** A copy of {@code matrix}, which other readers of the attempt share; {@link #flipAll} changes this one. */
        static Bits of(BlackMatrix matrix) {
            int width = matrix.width();
            int height = matrix.height();
            Bits bits = new Bits(width, height);
            System.arraycopy(matrix.words(), 0, bits.words, 0, bits.words.length);
            return bits;
        }

        /** A copy of these bits, which {@link #flipAll} can change without touching them. */
        Bits copy() {
            Bits bits = new Bits(width, height);
            System.arraycopy(words, 0, bits.words, 0, words.length);
            return bits;
        }

        boolean isIn(double x, double y) {
            return x >= 0 && x < width && y >= 0 && y < height;
        }

        boolean isIn(P p) {
            return isIn(p.x, p.y);
        }

        boolean get(int x, int y) {
            return (words[y * stride + (x >>> 6)] >>> x & 1L) != 0;
        }

        boolean get(P p) {
            return get(P.trunc(p.x), P.trunc(p.y));
        }

        void set(int x, int y) {
            words[y * stride + (x >>> 6)] |= 1L << x;
        }

        /** Sets the pixels of row {@code y} from {@code x} on whose bits are set in {@code bits}, the lowest first; none past the width. */
        void setBits(int x, int y, long bits) {
            int at = y * stride + (x >>> 6);
            int shift = x & 63;
            words[at] |= bits << shift;
            if (shift != 0 && (x >>> 6) + 1 < stride) {
                words[at + 1] |= bits >>> (64 - shift);
            }
        }

        /** {@code BitMatrix::flipAll}. Inverted reflectance is this matrix, not a new threshold. */
        void flipAll() {
            int tail = width & 63;
            long last = tail == 0 ? -1L : (1L << tail) - 1;
            for (int base = 0; base < words.length; base += stride) {
                for (int w = 0; w < stride - 1; w++) {
                    words[base + w] = ~words[base + w];
                }
                words[base + stride - 1] = ~words[base + stride - 1] & last;
            }
        }

        /** Black, white, or outside. Outside is neither. */
        int value(P p) {
            return value(p.x, p.y);
        }

        /** {@link #value(P)} of the point (x, y), without building it. */
        int value(double x, double y) {
            if (!isIn(x, y)) {
                return -1;
            }
            return get(P.trunc(x), P.trunc(y)) ? 1 : 0;
        }
    }

    /**
     * ISO/IEC 16022 and DMRE symbol sizes from zxing-cpp {@code VersionForDimensions}.
     * Pairs are {@code (symbolHeight, symbolWidth)}.
     */
    static final class Versions {
        private static final short[] PAIRS = {
                10, 10, 12, 12, 14, 14, 16, 16, 18, 18, 20, 20, 22, 22, 24, 24, 26, 26,
                32, 32, 36, 36, 40, 40, 44, 44, 48, 48, 52, 52, 64, 64, 72, 72, 80, 80,
                88, 88, 96, 96, 104, 104, 120, 120, 132, 132, 144, 144,
                8, 18, 8, 32, 12, 26, 12, 36, 16, 36, 16, 48,
                8, 48, 8, 64, 8, 80, 8, 96, 8, 120, 8, 144,
                12, 64, 12, 88, 16, 64, 20, 36, 20, 44, 20, 64,
                22, 48, 24, 48, 24, 64, 26, 40, 26, 48, 26, 64
        };

        private Versions() {
        }

        static boolean known(int height, int width) {
            if ((height & 1) != 0 || (width & 1) != 0 || height < 8 || height > 144) {
                return false;
            }
            for (int i = 0; i < PAIRS.length; i += 2) {
                if (PAIRS[i] == height && PAIRS[i + 1] == width) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Regression line from zxing-cpp {@code RegressionLine}. The points are kept in a pool that outlives
     * {@link #reset}: a tracer adds a point a step and resets its four lines at each start, and a copy a point
     * and a list a line were half of what a read with the Data Matrix detector allocated.
     */
    static final class Line {
        /** The first {@link #size} hold the line; the rest are kept for the next points. */
        private P[] points = new P[16];
        private int size;
        /** The points {@link #evaluate(double, boolean)} keeps, reused. */
        private P[] kept = new P[0];
        private final P inward = new P(0, 0);
        private double a = Double.NaN;
        private double b = Double.NaN;
        private double c = Double.NaN;

        void reset() {
            size = 0;
            inward.x = 0;
            inward.y = 0;
            a = b = c = Double.NaN;
        }

        int size() {
            return size;
        }

        boolean isEmpty() {
            return size == 0;
        }

        /** Point {@code i}, the line's own: valid until the line next changes, copied by whoever keeps it. */
        P point(int i) {
            return points[i];
        }

        P first() {
            return points[0];
        }

        P last() {
            return points[size - 1];
        }

        void reverse() {
            for (int i = 0, j = size - 1; i < j; i++, j--) {
                P swap = points[i];
                points[i] = points[j];
                points[j] = swap;
            }
        }

        void add(P p) {
            if (size == points.length) {
                points = Arrays.copyOf(points, size * 2);
            }
            P slot = points[size];
            if (slot == null) {
                points[size] = new P(p.x, p.y);
            } else {
                slot.x = p.x;
                slot.y = p.y;
            }
            size++;
            if (size == 1) {
                c = dotNormal(p.x, p.y);
            }
        }

        void pop() {
            size--;
        }

        /** {@code P.normalized(d)}, into the line's own vector. */
        void setInward(P d) {
            double len = P.length(d);
            if (len == 0.0) {
                inward.x = 0;
                inward.y = 0;
            } else {
                inward.x = d.x / len;
                inward.y = d.y / len;
            }
        }

        boolean valid() {
            return !Double.isNaN(a);
        }

        /** Two-point fit. The inward normal stays unset, matching the zxing-cpp constructor. */
        static Line through(P a, P b) {
            Line line = new Line();
            line.evaluate(new P[] {a, b}, 2);
            return line;
        }

        /** Fit through an existing point list without storing it. */
        static Line fit(List<P> source) {
            Line line = new Line();
            if (source.size() >= 2) {
                line.evaluate(source.toArray(new P[0]), source.size());
            }
            return line;
        }

        /**
         * False when the segment is short and nearly axis-aligned.
         * Matches {@code RegressionLine::isHighRes}.
         */
        boolean highRes() {
            if (size == 0) {
                return false;
            }
            double minX = points[0].x;
            double maxX = minX;
            double minY = points[0].y;
            double maxY = minY;
            for (int i = 0; i < size; i++) {
                P point = points[i];
                minX = Math.min(minX, point.x);
                maxX = Math.max(maxX, point.x);
                minY = Math.min(minY, point.y);
                maxY = Math.max(maxY, point.y);
            }
            double dx = maxX - minX;
            double dy = maxY - minY;
            double len = Math.max(Math.abs(dx), Math.abs(dy));
            double steps = Math.min(Math.abs(dx), Math.abs(dy));
            return steps > 2 || len > 50;
        }

        int length() {
            if (size < 2) {
                return 0;
            }
            return (int) P.distance(points[0], points[size - 1]);
        }

        P normal() {
            return valid() ? new P(a, b) : inward.copy();
        }

        /** {@code P.dot(normal(), (x, y))} without the point. */
        private double dotNormal(double x, double y) {
            return valid() ? a * x + b * y : inward.x * x + inward.y * y;
        }

        double signedDistance(P p) {
            return dotNormal(p.x, p.y) - c;
        }

        double distance(P p) {
            return Math.abs(signedDistance(p));
        }

        P project(P p) {
            boolean valid = valid();
            double nx = valid ? a : inward.x;
            double ny = valid ? b : inward.y;
            double distance = signedDistance(p);
            return new P(p.x - nx * distance, p.y - ny * distance);
        }

        P centroid() {
            double x = 0;
            double y = 0;
            for (int i = 0; i < size; i++) {
                x += points[i].x;
                y += points[i].y;
            }
            return new P(x / size, y / size);
        }

        boolean evaluate() {
            return evaluate(points, size);
        }

        boolean evaluate(double maxSignedDist, boolean updatePoints) {
            boolean ok = evaluate(points, size);
            if (maxSignedDist > 0) {
                if (kept.length < size) {
                    kept = new P[points.length];
                }
                System.arraycopy(points, 0, kept, 0, size);
                int count = size;
                while (true) {
                    int before = count;
                    count = 0;
                    for (int i = 0; i < before; i++) {
                        double sd = signedDistance(kept[i]);
                        if (!(sd > maxSignedDist || sd < -2 * maxSignedDist)) {
                            kept[count++] = kept[i];
                        }
                    }
                    if (count < before / 2 || count < 2) {
                        return false;
                    }
                    if (before == count) {
                        break;
                    }
                    ok = evaluate(kept, count);
                }
                if (updatePoints) {
                    // the kept points to the front in their order, the others behind them for the next points
                    for (int i = 0, k = 0; i < size && k < count; i++) {
                        if (points[i] == kept[k]) {
                            P swap = points[k];
                            points[k] = points[i];
                            points[i] = swap;
                            k++;
                        }
                    }
                    size = count;
                }
            }
            return ok;
        }

        private boolean evaluate(P[] source, int count) {
            if (count < 2) {
                return false;
            }
            double mx = 0;
            double my = 0;
            for (int i = 0; i < count; i++) {
                mx += source[i].x;
                my += source[i].y;
            }
            mx /= count;
            my /= count;
            double sumXX = 0;
            double sumYY = 0;
            double sumXY = 0;
            for (int i = 0; i < count; i++) {
                double dx = source[i].x - mx;
                double dy = source[i].y - my;
                sumXX += dx * dx;
                sumYY += dy * dy;
                sumXY += dx * dy;
            }
            double na;
            double nb;
            if (sumYY >= sumXX) {
                double l = Math.sqrt(sumYY * sumYY + sumXY * sumXY);
                if (l == 0.0) {
                    a = Double.NaN;
                    return false;
                }
                na = sumYY / l;
                nb = -sumXY / l;
            } else {
                double l = Math.sqrt(sumXX * sumXX + sumXY * sumXY);
                if (l == 0.0) {
                    a = Double.NaN;
                    return false;
                }
                na = sumXY / l;
                nb = -sumXX / l;
            }
            if (inward.x * na + inward.y * nb < 0) {
                na = -na;
                nb = -nb;
            }
            a = na;
            b = nb;
            c = dotNormal(mx, my);
            return valid() ? inward.x * a + inward.y * b > 0.5 : inward.x * inward.x + inward.y * inward.y > 0.5;
        }
        /**
         * Module count along the timing edge. {@code modules()} in {@code DMRegressionLine}.
         * Returns the number of two-module steps; the caller doubles it.
         */
        double modules(P beg, P end) {
            if (size <= 3) {
                return 0;
            }
            evaluate(1.2, true);
            if (size < 2) {
                return 0;
            }
            List<Double> gaps = new ArrayList<>();
            for (int i = 1; i < size; i++) {
                gaps.add(P.distance(project(points[i]), project(points[i - 1])));
            }
            double unit = P.length(P.bresenham(P.sub(points[size - 1], points[0])));
            double sumFront = P.distance(beg, project(points[0])) - unit;
            double sumBack = 0;
            List<Double> mods = new ArrayList<>();
            for (double dist : gaps) {
                if (dist > 1.9 * unit) {
                    mods.add(sumBack);
                    sumBack = 0;
                }
                sumFront += dist;
                sumBack += dist;
                if (dist > 1.9 * unit) {
                    mods.add(sumFront);
                    sumFront = 0;
                }
            }
            if (mods.isEmpty()) {
                return 0;
            }
            mods.add(sumFront + P.distance(end, project(points[size - 1])));
            mods.set(0, 0.0);
            double lineLength = P.distance(beg, end) - unit;
            double min = Double.POSITIVE_INFINITY;
            double max = Double.NEGATIVE_INFINITY;
            for (int i = 1; i < mods.size(); i++) {
                min = Math.min(min, mods.get(i));
                max = Math.max(max, mods.get(i));
            }
            double mean = averagePositive(mods);
            if (max > 2 * min) {
                for (int i = 1; i < mods.size() - 2; i++) {
                    double left = mods.get(i);
                    double skip = mods.get(i + 2);
                    if (left > 0 && left + skip < mean * 1.4) {
                        mods.set(i, left + skip);
                        mods.set(i + 2, 0.0);
                    } else if (left > mean * 1.6) {
                        mods.set(i, 0.0);
                    }
                }
                mean = averagePositive(mods);
            }
            if (!(mean > 0)) {
                return 0;
            }
            return lineLength / mean;
        }

        boolean truncateIfL() {
            int n = size;
            if (n < 16) {
                return false;
            }
            Line chord = new Line();
            chord.add(points[0]);
            chord.add(points[n - 1]);
            chord.evaluate();
            if (chord.distance(points[n / 2]) < 5) {
                return false;
            }
            int maxIndex = 0;
            double maxD = 0;
            for (int i = 0; i < n; i++) {
                double d = chord.distance(points[i]);
                if (d > maxD) {
                    maxD = d;
                    maxIndex = i;
                }
            }
            P corner = points[maxIndex];
            double lenL = P.distance(points[0], corner) - 1;
            double lenB = P.distance(corner, points[n - 1]) - 1;
            if (maxD < Math.min(lenL, lenB) / 2) {
                return false;
            }
            setInward(P.sub(points[n - 1], corner));
            if (maxIndex <= 1) {
                return false;
            }
            size = maxIndex - 1;
            return size >= 2;
        }

        private static double averagePositive(List<Double> values) {
            double sum = 0;
            int num = 0;
            for (double v : values) {
                if (v > 0) {
                    sum += v;
                    num++;
                }
            }
            return num == 0 ? 0 : sum / num;
        }
    }

    static P intersect(Line l1, Line l2) {
        double d = l1.a * l2.b - l1.b * l2.a;
        double x = (l1.c * l2.b - l1.b * l2.c) / d;
        double y = (l1.a * l2.c - l1.c * l2.a) / d;
        return new P(x, y);
    }

    /** The solution of the linear equations in the rows of {@code a}, whose last column is their right side; null without one. It writes to {@code a}. */
    static double[] solve(double[][] a) {
        int n = a.length;
        for (int column = 0; column < n; column++) {
            int pivot = column;
            for (int r = column + 1; r < n; r++) {
                if (Math.abs(a[r][column]) > Math.abs(a[pivot][column])) {
                    pivot = r;
                }
            }
            double[] swap = a[column];
            a[column] = a[pivot];
            a[pivot] = swap;
            if (Math.abs(a[column][column]) < 1e-12) {
                return null;
            }
            for (int r = 0; r < n; r++) {
                if (r != column) {
                    double factor = a[r][column] / a[column][column];
                    for (int k = column; k <= n; k++) {
                        a[r][k] -= factor * a[column][k];
                    }
                }
            }
        }
        double[] x = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = a[i][n] / a[i][i];
        }
        return x;
    }

    /** Perspective map from zxing-cpp {@code PerspectiveTransform}. Points are TL, TR, BR, BL. */
    static final class Warp {
        private double a11, a12, a13, a21, a22, a23, a31, a32, a33 = Double.NaN;

        private Warp() {
        }

        private Warp(double a11, double a21, double a31, double a12, double a22, double a32, double a13, double a23, double a33) {
            this.a11 = a11;
            this.a12 = a12;
            this.a13 = a13;
            this.a21 = a21;
            this.a22 = a22;
            this.a23 = a23;
            this.a31 = a31;
            this.a32 = a32;
            this.a33 = a33;
        }

        boolean valid() {
            return !Double.isNaN(a33);
        }

        static Warp between(P[] src, P[] dst) {
            Warp warp = new Warp();
            if (!convex(src) || !convex(dst)) {
                return warp;
            }
            Warp toDst = unitTo(dst);
            Warp toSrc = unitTo(src);
            return toDst.times(toSrc.inverse());
        }

        /**
         * The homography nearest to {@code points}, each its x and y before and after and its weight, by
         * linear least squares; null when they do not fix one. {@code size} is about the extent before.
         */
        static Warp fit(List<double[]> points, double size) {
            double mx = 0;
            double my = 0;
            for (double[] p : points) {
                mx += p[2] / points.size();
                my += p[3] / points.size();
            }
            double scale = 0;
            for (double[] p : points) {
                scale = Math.max(scale, Math.hypot(p[2] - mx, p[3] - my));
            }
            if (!(scale > 0)) {
                return null;
            }
            double[][] a = new double[8][9];
            double[] row = new double[9];
            for (double[] p : points) {
                double u = p[0] / size - 0.5;
                double v = p[1] / size - 0.5;
                for (int axis = 0; axis < 2; axis++) {
                    double at = axis == 0 ? (p[2] - mx) / scale : (p[3] - my) / scale;
                    Arrays.fill(row, 0);
                    row[axis * 3] = u;
                    row[axis * 3 + 1] = v;
                    row[axis * 3 + 2] = 1;
                    row[6] = -u * at;
                    row[7] = -v * at;
                    row[8] = at;
                    for (int i = 0; i < 8; i++) {
                        for (int j = 0; j < 9; j++) {
                            a[i][j] += p[4] * row[i] * row[j];
                        }
                    }
                }
            }
            double[] h = solve(a);
            if (h == null) {
                return null;
            }
            // Back from the scaled coordinates: u = x / size - 0.5 before, at * scale + m after.
            double g = h[6] / size;
            double k = h[7] / size;
            double w = 1 - 0.5 * h[6] - 0.5 * h[7];
            double[] x = {h[0] / size, h[1] / size, h[2] - 0.5 * h[0] - 0.5 * h[1]};
            double[] y = {h[3] / size, h[4] / size, h[5] - 0.5 * h[3] - 0.5 * h[4]};
            Warp warp = new Warp();
            warp.a11 = x[0] * scale + mx * g;
            warp.a21 = x[1] * scale + mx * k;
            warp.a31 = x[2] * scale + mx * w;
            warp.a12 = y[0] * scale + my * g;
            warp.a22 = y[1] * scale + my * k;
            warp.a32 = y[2] * scale + my * w;
            warp.a13 = g;
            warp.a23 = k;
            warp.a33 = w;
            // The symbol has to lie on one side of the horizon.
            for (double[] corner : new double[][]{{0, 0}, {size, 0}, {0, size}, {size, size}}) {
                if (!(g * corner[0] + k * corner[1] + w > 0)) {
                    return null;
                }
            }
            return warp;
        }

        P apply(P p) {
            double denom = a13 * p.x + a23 * p.y + a33;
            return new P((a11 * p.x + a21 * p.y + a31) / denom, (a12 * p.x + a22 * p.y + a32) / denom);
        }

        P apply(double x, double y) {
            return apply(new P(x, y));
        }

        private Warp inverse() {
            return new Warp(
                    a22 * a33 - a23 * a32,
                    a23 * a31 - a21 * a33,
                    a21 * a32 - a22 * a31,
                    a13 * a32 - a12 * a33,
                    a11 * a33 - a13 * a31,
                    a12 * a31 - a11 * a32,
                    a12 * a23 - a13 * a22,
                    a13 * a21 - a11 * a23,
                    a11 * a22 - a12 * a21
            );
        }

        private Warp times(Warp o) {
            return new Warp(
                    a11 * o.a11 + a21 * o.a12 + a31 * o.a13,
                    a11 * o.a21 + a21 * o.a22 + a31 * o.a23,
                    a11 * o.a31 + a21 * o.a32 + a31 * o.a33,
                    a12 * o.a11 + a22 * o.a12 + a32 * o.a13,
                    a12 * o.a21 + a22 * o.a22 + a32 * o.a23,
                    a12 * o.a31 + a22 * o.a32 + a32 * o.a33,
                    a13 * o.a11 + a23 * o.a12 + a33 * o.a13,
                    a13 * o.a21 + a23 * o.a22 + a33 * o.a23,
                    a13 * o.a31 + a23 * o.a32 + a33 * o.a33
            );
        }

        private static Warp unitTo(P[] q) {
            P q0 = q[0];
            P q1 = q[1];
            P q2 = q[2];
            P q3 = q[3];
            P d3 = P.sub(P.add(q0, q2), P.add(q1, q3));
            if (d3.x == 0 && d3.y == 0) {
                return new Warp(
                        q1.x - q0.x, q2.x - q1.x, q0.x,
                        q1.y - q0.y, q2.y - q1.y, q0.y,
                        0, 0, 1
                );
            }
            P d1 = P.sub(q1, q2);
            P d2 = P.sub(q3, q2);
            double denom = P.cross(d1, d2);
            double pa13 = P.cross(d3, d2) / denom;
            double pa23 = P.cross(d1, d3) / denom;
            return new Warp(
                    q1.x - q0.x + pa13 * q1.x, q3.x - q0.x + pa23 * q3.x, q0.x,
                    q1.y - q0.y + pa13 * q1.y, q3.y - q0.y + pa23 * q3.y, q0.y,
                    pa13, pa23, 1
            );
        }

        private static boolean convex(P[] poly) {
            boolean sign = false;
            double low = Double.POSITIVE_INFINITY;
            double high = 0;
            int n = poly.length;
            for (int i = 0; i < n; i++) {
                P d1 = P.sub(poly[(i + 2) % n], poly[(i + 1) % n]);
                P d2 = P.sub(poly[i], poly[(i + 1) % n]);
                double cp = P.cross(d1, d2);
                double abs = Math.abs(cp);
                low = Math.min(low, abs);
                high = Math.max(high, abs);
                if (i == 0) {
                    sign = cp > 0;
                } else if (sign != (cp > 0)) {
                    return false;
                }
            }
            return high / low < 4.0;
        }
    }
}
