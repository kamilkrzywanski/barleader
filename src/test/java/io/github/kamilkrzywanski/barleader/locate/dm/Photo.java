/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.Barcode;
import io.github.kamilkrzywanski.barleader.QrCode;
import io.github.kamilkrzywanski.barleader.image.GrayU8;

/** A symbol drawn with modules of {@code module} pixels, turned by {@code degrees}, on bent paper, out of focus or shaken. */
final class Photo {
    /** Whether a module is dark. */
    interface Modules {
        boolean dark(int x, int y);
    }

    final int width;
    final int height;
    private final Modules modules;
    final double module;
    private final double cos;
    private final double sin;
    private final int side;
    GrayU8 image;

    Photo(QrCode code, double module, int degrees) {
        this(code.size(), code.size(), code::isDark, module, degrees);
    }

    Photo(Barcode code, double module, int degrees) {
        this(code.width(), code.height(), code::isDark, module, degrees);
    }

    private Photo(int width, int height, Modules modules, double module, int degrees) {
        this.width = width;
        this.height = height;
        this.modules = modules;
        this.module = module;
        cos = Math.cos(Math.toRadians(degrees));
        sin = Math.sin(Math.toRadians(degrees));
        side = (int) ((Math.max(width, height) + 8) * module * 1.45);
    }

    double[] pixel(double u, double v) {
        double x = (u - width / 2.0) * module;
        double y = (v - height / 2.0) * module;
        return new double[]{cos * x - sin * y + side / 2.0, sin * x + cos * y + side / 2.0};
    }

    /** Draws it on paper that bulges, so that the middle of each row lies up to {@code off} modules off the line between its ends. */
    Photo bend(double off) {
        image = new GrayU8(side, side);
        for (int py = 0; py < side; py++) {
            for (int px = 0; px < side; px++) {
                int ink = 0;
                for (int part = 0; part < 9; part++) {
                    double x = px + (part % 3 + 0.5) / 3 - side / 2.0;
                    double y = py + (part / 3 + 0.5) / 3 - side / 2.0;
                    double u = (cos * x + sin * y) / module + width / 2.0;
                    double v = (-sin * x + cos * y) / module + height / 2.0 + off * Math.sin(Math.PI * u / width);
                    int column = (int) Math.floor(u);
                    int row = (int) Math.floor(v);
                    ink += column >= 0 && row >= 0 && column < width && row < height && modules.dark(column, row) ? 1 : 0;
                }
                image.set(px, py, 210 - 160 * ink / 9);
            }
        }
        return this;
    }

    /** Spreads each point over a disc of {@code radius} modules, as a lens out of focus. */
    Photo defocus(double radius) {
        int reach = (int) Math.ceil(radius * module + 1);
        return spread(reach, (x, y) -> Math.max(0, Math.min(1, radius * module + 0.5 - Math.hypot(x, y))));
    }

    /** Spreads each point over a line of {@code length} modules at {@code degrees}. */
    Photo shake(double length, int degrees) {
        double alongX = Math.cos(Math.toRadians(degrees));
        double alongY = Math.sin(Math.toRadians(degrees));
        int reach = (int) Math.ceil(length * module / 2 + 1);
        return spread(reach, (x, y) -> Math.abs(x * alongX + y * alongY) > length * module / 2
                ? 0 : Math.max(0, 1 - Math.abs(y * alongX - x * alongY)));
    }

    private Photo spread(int reach, java.util.function.DoubleBinaryOperator weight) {
        GrayU8 out = new GrayU8(side, side);
        double[][] weights = new double[2 * reach + 1][2 * reach + 1];
        double total = 0;
        for (int j = -reach; j <= reach; j++) {
            for (int i = -reach; i <= reach; i++) {
                weights[j + reach][i + reach] = weight.applyAsDouble(i, j);
                total += weights[j + reach][i + reach];
            }
        }
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                double sum = 0;
                for (int j = -reach; j <= reach; j++) {
                    for (int i = -reach; i <= reach; i++) {
                        sum += weights[j + reach][i + reach]
                                * image.get(Math.max(0, Math.min(side - 1, x + i)), Math.max(0, Math.min(side - 1, y + j)));
                    }
                }
                out.set(x, y, (int) Math.round(sum / total));
            }
        }
        image = out;
        return this;
    }

    /** Both images on one, beside each other on paper of the same gray. */
    static GrayU8 beside(GrayU8 one, GrayU8 other) {
        GrayU8 both = new GrayU8(one.width + other.width, Math.max(one.height, other.height));
        java.util.Arrays.fill(both.data, (byte) 210);
        for (int y = 0; y < both.height; y++) {
            for (int x = 0; x < both.width; x++) {
                GrayU8 from = x < one.width ? one : other;
                int at = x < one.width ? x : x - one.width;
                if (y < from.height) {
                    both.set(x, y, from.get(at, y));
                }
            }
        }
        return both;
    }
}
