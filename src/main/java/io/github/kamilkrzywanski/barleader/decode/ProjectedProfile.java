/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.image.PixelMap;

/**
 * Across a tilted symbol, consecutive rows see the bars at different subpixel phases.
 * Project the sensor samples directly onto the scan axis, avoiding the two interpolations
 * of sampling an upright strip and then shearing its rows. Only the shear estimate
 * still comes from the upright strip.
 */
final class ProjectedProfile {
    private static final int FINE = GrayProfile.FINE;
    private static final double[] KERNEL = kernel();

    private ProjectedProfile() {
    }

    // Gaussian with sigma one profile sample (a quarter pixel), tabulated at 1/64 px.
    private static double[] kernel() {
        double[] table = new double[128];
        for (int i = 0; i < table.length; i++) {
            double x = i / 16.0;
            table[i] = Math.exp(-0.5 * x * x);
        }
        return table;
    }

    static double[] sample(GrayU8 image, PixelMap toSource, int width, int y, int half, double slope) {
        var origin = toSource.toSource(0, 0);
        var next = toSource.toSource(1, 0);
        double ux = next.x() - origin.x();
        double uy = next.y() - origin.y();
        return project(image, width, half, slope, origin.x() - y * uy, origin.y() + y * ux,
                ux, uy, -uy, ux, 1);
    }

    // Segment boxes are parallelograms. Map pixels back with the inverse
    // of the two measured basis vectors, not a pure rotation.
    static double[] segment(GrayU8 image, PixelMap toSource, int width, int y, int half, double slope) {
        var origin = toSource.toSource(0, 0);
        var next = toSource.toSource(1, 0);
        double ux = next.x() - origin.x();
        double uy = next.y() - origin.y();
        var vertical = toSource.toSource(0, 1);
        double vx = vertical.x() - origin.x();
        double vy = vertical.y() - origin.y();
        double x0 = origin.x() + y * vx;
        double y0 = origin.y() + y * vy;
        double det = ux * vy - uy * vx;
        if (Math.abs(det) < 0.5) {
            return new double[0];
        }
        return project(image, width, half, slope, x0, y0, ux, uy, vx, vy, 1.0 / det);
    }

    private static double[] project(GrayU8 image, int width, int half, double slope, double x0, double y0,
                                   double ux, double uy, double vx, double vy, double inv) {
        int length = (width - 1) * FINE;
        double[] values = new double[length];
        double[] weights = new double[length];
        // Clip the rotated band to the frame, leaving room for the kernel at its ends.
        double endX = (width - 1) * ux, endY = (width - 1) * uy;
        double marginX = Math.abs(vx) * half + 3, marginY = Math.abs(vy) * half + 3;
        int minX = Math.max(0, (int) Math.floor(x0 + Math.min(0, endX) - marginX));
        int maxX = Math.min(image.width - 1, (int) Math.ceil(x0 + Math.max(0, endX) + marginX));
        int minY = Math.max(0, (int) Math.floor(y0 + Math.min(0, endY) - marginY));
        int maxY = Math.min(image.height - 1, (int) Math.ceil(y0 + Math.max(0, endY) + marginY));
        for (int yy = minY; yy <= maxY; yy++) {
            for (int xx = minX; xx <= maxX; xx++) {
                double offset = ((yy - y0) * ux - (xx - x0) * uy) * inv;
                if (Math.abs(offset) > half + 0.5) {
                    continue;
                }
                double u = (((xx - x0) * vy - (yy - y0) * vx) * inv - offset * slope) * FINE;
                int at = (int) Math.floor(u);
                int value = image.get(xx, yy);
                for (int i = Math.max(0, at - 7); i <= at + 8 && i < length; i++) {
                    int index = (int) (Math.abs(i - u) * 16);
                    if (index < KERNEL.length) {
                        double weight = KERNEL[index];
                        weights[i] += weight;
                        values[i] += weight * value;
                    }
                }
            }
        }
        for (int i = 0; i < length; i++) {
            values[i] = weights[i] < 1e-6 ? 255 : values[i] / weights[i];
        }
        return values;
    }
}
