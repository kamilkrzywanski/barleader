/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import static io.github.kamilkrzywanski.barleader.locate.dm.GridPattern.QUIET;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Bits;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.P;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Warp;

import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * The grid of a symbol on the gray image, held by four of its points, which climb to where the gray agrees best with
 * the {@link GridPattern} of its kind and size, and the reading of its modules: as they are, on the grid bent onto them
 * ({@link GridMesh}), and with their blur taken out ({@link GridUnblur}).
 */
final class GridFit {
    /**
     * How many modules each way the light is taken from before the blur is taken out: so many that the modules themselves
     * hardly change it, as a mean over few takes a part of the blur away that no blur then explains, and few for a shadow.
     */
    private static final int[] LIGHT = {25, 6};

    final GridPattern pattern;
    private final P[] modules;
    private final P[] at;
    /** The one of the points that nothing holds and that moves twice as far, or -1. */
    private final int loose;
    double agreement;

    /** {@code at} are the places in the image of the points at {@code modules}, clockwise from the top left. */
    GridFit(GridPattern pattern, P[] modules, P[] at, int loose) {
        this.pattern = pattern;
        this.modules = modules;
        this.at = at;
        this.loose = loose;
    }

    Warp warp() {
        return Warp.between(modules, at);
    }

    double agreement(GrayU8 gray, boolean rough) {
        Warp warp = warp();
        return warp.valid() ? pattern.agreement(gray, warp, rough) : -1;
    }

    /** Moves the corners, one after another, by steps from {@code from} down to {@code to} pixels, while that makes the patterns agree better. */
    void climb(GrayU8 gray, double from, double to, boolean rough) {
        agreement = agreement(gray, rough);
        for (double step = from; step >= to; step /= 2) {
            boolean moved = true;
            for (int round = 0; moved && round < 10; round++) {
                moved = false;
                for (int corner = 0; corner < 4; corner++) {
                    double size = corner == loose ? 2 * step : step;
                    for (int way = 0; way < 4; way++) {
                        P p = at[corner];
                        double x = p.x;
                        double y = p.y;
                        p.x += way == 0 ? size : way == 1 ? -size : 0;
                        p.y += way == 2 ? size : way == 3 ? -size : 0;
                        double here = agreement(gray, rough);
                        if (here > agreement + 1e-5) {
                            agreement = here;
                            moved = true;
                        } else {
                            p.x = x;
                            p.y = y;
                        }
                    }
                }
            }
        }
    }

    /** Decodes the modules as they are, then on the bent grid, then with the blur taken out. */
    static <T> T decode(GrayU8 gray, GridPattern pattern, Warp warp, Function<Bits, T> read) {
        T hit = plain(gray, pattern, warp, read);
        return hit != null ? hit : thorough(gray, pattern, warp, read);
    }

    /** Reads the modules as they are. */
    static <T> T plain(GrayU8 gray, GridPattern pattern, Warp warp, Function<Bits, T> read) {
        return decode(sample(gray, pattern, warp::apply), read);
    }

    /** Reads them on the bent grid, then with the blur taken out. */
    static <T> T thorough(GrayU8 gray, GridPattern pattern, Warp warp, Function<Bits, T> read) {
        double[][] modules = sample(gray, pattern, warp::apply);
        GridMesh mesh = new GridMesh(gray, pattern, warp, new GridUnblur.Darkness(modules, 5));
        modules = sample(gray, pattern, mesh::apply);
        T hit = decode(modules, read);
        if (hit != null) {
            return hit;
        }
        for (int light : LIGHT) {
            double[][] dark = new GridUnblur.Darkness(modules, light).dark;
            double[][] sharp = null;
            for (int size = 1; size <= 2; size++) {
                sharp = GridUnblur.sharpened(dark, pattern.known, sharp, size);
                if (sharp == null) {
                    break;
                }
                hit = symbol(sharp, read);
                for (int blur = size; hit == null && blur <= 2; blur++) {
                    double[][] unblurred = GridUnblur.unblurred(dark, pattern.known, sharp, blur);
                    hit = unblurred == null ? null : symbol(unblurred, read);
                }
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    /** Each module against those around it, near and a little farther. */
    private static <T> T decode(double[][] modules, Function<Bits, T> read) {
        T hit = symbol(new GridUnblur.Darkness(modules, 4).dark, read);
        return hit != null ? hit : symbol(new GridUnblur.Darkness(modules, 7).dark, read);
    }

    private static <T> T symbol(double[][] dark, Function<Bits, T> read) {
        Bits bits = new Bits(dark[0].length - 2 * QUIET, dark.length - 2 * QUIET);
        for (int y = 0; y < bits.height; y++) {
            for (int x = 0; x < bits.width; x++) {
                if (dark[y + QUIET][x + QUIET] > 0) {
                    bits.set(x, y);
                }
            }
        }
        return read.apply(bits);
    }

    /** One last sample after the ordinary fits missed. A module within 0.15 local
     * standard deviations of the threshold marks its entire word as uncertain. */
    static <T> T retry(GrayU8 gray, GridPattern pattern, Warp warp,
                       BiFunction<Bits, Bits, T> read) {
        double[][] dark = new GridUnblur.Darkness(sample(gray, pattern, warp::apply), 4).dark;
        Bits weak = new Bits(pattern.width, pattern.height);
        int count = 0;
        for (int y = 0; y < weak.height; y++) {
            for (int x = 0; x < weak.width; x++) {
                if (Math.abs(dark[y + QUIET][x + QUIET]) < 0.15) {
                    weak.set(x, y);
                    count++;
                }
            }
        }
        return count < 3 ? null : symbol(dark, bits -> read.apply(bits, weak));
    }

    private interface Place {
        P of(double u, double v);
    }

    /** The mean gray in the middle of every module and of the quiet zone around, as row and column. */
    private static double[][] sample(GrayU8 gray, GridPattern pattern, Place place) {
        double[][] out = new double[pattern.height + 2 * QUIET][pattern.width + 2 * QUIET];
        for (int y = 0; y < out.length; y++) {
            for (int x = 0; x < out[y].length; x++) {
                double sum = 0;
                for (int j = -1; j <= 1; j++) {
                    for (int i = -1; i <= 1; i++) {
                        P at = place.of(x - QUIET + 0.5 + 0.2 * i, y - QUIET + 0.5 + 0.2 * j);
                        sum += GridPattern.gray(gray, at.x, at.y);
                    }
                }
                out[y][x] = sum / 9;
            }
        }
        return out;
    }
}
