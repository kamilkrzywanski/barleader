/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.decode.Decoded;
import io.github.kamilkrzywanski.barleader.image.GrayImages;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.locate.dm.DataMatrixDetector.Found;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Bits;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.P;
import io.github.kamilkrzywanski.barleader.locate.dm.EdgePatches.Patch;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Data Matrix symbols read from the gray image, where they are too small, blurred or bent for the edge trace. Each patch
 * with edges in two directions ({@link EdgePatches}) is taken for a symbol, dark on light and the other way round: its
 * sides move to where the gray steps most, two that meet have to be more solid than the other two, and the rhythm of
 * those tells how many modules there may be, which a blur makes fainter and leaves as fast. The grid of each such size then climbs to where the gray agrees
 * best with its L, its clock tracks and the quiet zone ({@link DmPattern}), and the best are decoded as they are, bent
 * and with their blur taken out ({@link GridFit}). The error correction decides whether it is a symbol.
 */
public final class DmFit {
    /** The most pixels of the largest copy searched. */
    private static final long LARGEST = 13_000_000;
    /** The least shorter side of a copy worth a search. */
    private static final int LEAST_SIDE = 60;
    private static final int MOST_PATCHES = 80;
    /** The fewest pixels of the frame a module may span. */
    private static final double SMALLEST = 0.9;
    /** How far a side of a patch moves out and in, and each of its ends after that, in steps of a share of the symbol. */
    private static final int OUT = 4;
    private static final int IN = 8;
    private static final int TURN = 5;
    private static final double MOVE = 0.02;
    /** How far from a line the gray on both sides of it is taken, in such steps. */
    private static final double WIDE = 0.7;
    /** The least step of gray over a side. */
    private static final double SIDE = 4;
    /** The places along a side its step is taken from, and the fewest its modules are counted from. */
    private static final int PLACES = 24;
    private static final int ALONG = 48;
    /** How deep in a side its modules are counted, in pixels: where they show best. */
    private static final double[] DEEP = {0.8, 1.5, 2.5};
    /** The least of a solid side that is dark, the most of the clock tracks, and how much more of the solid sides is. */
    private static final double SOLID = 0.6;
    private static final double BROKEN = 0.85;
    private static final double APART = 0.1;
    /** The fewest and the most modules along a side, and how many sizes are tried, those first whose clock tracks have the strongest rhythm. */
    private static final int LEAST_MODULES = 8;
    private static final int MOST_MODULES = 144;
    private static final int SIZES = 8;
    /** How well the gray has to agree with a size before its corners climb, after the first climb and before it is decoded. */
    private static final double BEGIN = 0.65;
    private static final double ROUGH = 0.85;
    private static final double SURE = 0.85;
    /** How many sizes are decoded as they are, and then bent and with their blur taken out, the best first. */
    private static final int PLAIN = 8;
    private static final int THOROUGH = 3;

    private final FitFrame frame;
    private final GrayU8[] inverted = new GrayU8[FitFrame.LEVELS];
    private final List<Found> found = new ArrayList<>();

    private DmFit(GrayU8 gray, List<List<ImagePoint>> read) {
        frame = new FitFrame(gray, read);
    }

    /** The Data Matrix symbols of {@code gray} outside the corners of those already {@code read}; only the first without {@code all}. */
    public static List<Found> read(GrayU8 gray, List<List<ImagePoint>> read, boolean all) {
        DmFit fit = new DmFit(gray, read);
        List<Patch> patches = new ArrayList<>();
        int level = 0;
        while ((long) gray.width * gray.height >> 2 * level > LARGEST) {
            level++;
        }
        for (; level < FitFrame.LEVELS && Math.min(gray.width, gray.height) >> level >= LEAST_SIDE; level++) {
            EdgePatches.find(fit.frame.copy(level), level, patches);
        }
        patches.sort(Comparator.comparingDouble(Patch::weight).reversed());
        int tried = 0;
        for (Patch patch : patches) {
            if (!all && !fit.found.isEmpty() || tried == MOST_PATCHES) {
                break;
            }
            if (!fit.used(patch)) {
                tried++;
                fit.read(patch);
            }
        }
        return fit.found;
    }

    /** The frame halved {@code level} times, inverted where {@code sign} is -1, so that the symbols are dark on light. */
    private GrayU8 copy(int level, int sign) {
        if (sign > 0) {
            return frame.copy(level);
        }
        if (inverted[level] == null) {
            inverted[level] = GrayImages.invert(frame.copy(level));
        }
        return inverted[level];
    }

    /** Whether the middle of {@code patch} lies in a symbol already read. */
    private boolean used(Patch patch) {
        int size = 1 << patch.level();
        return frame.used((patch.x0() + patch.x1()) / 2.0 * size, (patch.y0() + patch.y1()) / 2.0 * size);
    }

    private void read(Patch patch) {
        GrayU8 view = frame.copy(patch.level());
        P[] rectangle = EdgePatches.rectangle(view, patch);
        if (rectangle == null) {
            return;
        }
        Side[] sides = new Side[4];
        for (int i = 0; i < 4; i++) {
            sides[i] = new Side(view, rectangle[i], rectangle[(i + 1) % 4], rectangle[(i + 2) % 4]);
        }
        for (int sign = 1; sign >= -1; sign -= 2) {
            P[] corners = corners(sides, sign);
            if (corners != null && read(patch.level(), corners, sign)) {
                return;
            }
        }
    }

    /** A side of a rectangle from {@code a} to {@code b}, with the steps of gray over it moved as it is by each number of steps. */
    private static final class Side {
        private final GrayU8 view;
        private final P a;
        private final P b;
        /** A step into the rectangle. */
        private final double nx;
        private final double ny;
        /** How far in and out of a line the gray is taken from, in pixels: a step between two lines is seen from one of them. */
        private final double off;
        private final double[] steps = new double[OUT + IN + 1];

        Side(GrayU8 view, P a, P b, P next) {
            this.view = view;
            this.a = a;
            this.b = b;
            double deep = P.distance(b, next);
            double step = Math.max(0.5, MOVE * deep);
            off = Math.max(1, step * WIDE);
            step /= deep;
            nx = (next.x - b.x) * step;
            ny = (next.y - b.y) * step;
            for (int i = 0; i < steps.length; i++) {
                steps[i] = step(i - OUT, i - OUT);
            }
        }

        /** How much darker the gray is inside the line whose ends moved by {@code from} and {@code to} steps than outside, a little less the farther they moved. */
        private double step(int from, int to) {
            double ax = a.x + nx * from;
            double ay = a.y + ny * from;
            double dx = b.x + nx * to - ax;
            double dy = b.y + ny * to - ay;
            double length = Math.sqrt(dx * dx + dy * dy);
            double ix = -dy / length * off;
            double iy = dx / length * off;
            double sum = 0;
            for (int i = 0; i < PLACES; i++) {
                double t = (i + 0.5) / PLACES;
                double x = ax + t * dx;
                double y = ay + t * dy;
                sum += GridPattern.gray(view, x - ix, y - iy) - GridPattern.gray(view, x + ix, y + iy);
            }
            return sum / PLACES * (1 - 0.01 * (Math.abs(from) + Math.abs(to)));
        }

        /** Strongest parallel step for this polarity, or -1 without enough contrast. */
        int strongest(int sign) {
            double best = SIDE;
            int at = -1;
            for (int i = 0; i < steps.length; i++) {
                if (sign * steps[i] > best) {
                    best = sign * steps[i];
                    at = i;
                }
            }
            return at;
        }

        /** Refine each end of the strongest line in turn. */
        P[] best(int sign, int at) {
            double best = sign * steps[at];
            int from = at - OUT;
            int to = from;
            int kept = from;
            for (int move = from - TURN; move <= from + TURN; move++) {
                if (move == to) {
                    continue; // Already measured as a parallel step.
                }
                double here = sign * step(move, to);
                if (here > best) {
                    best = here;
                    kept = move;
                }
            }
            from = kept;
            kept = to;
            for (int move = to - TURN; move <= to + TURN; move++) {
                if (move == to) {
                    continue; // Already measured when choosing the first end.
                }
                double here = sign * step(from, move);
                if (here > best) {
                    best = here;
                    kept = move;
                }
            }
            to = kept;
            return new P[]{new P(a.x + nx * from, a.y + ny * from), new P(b.x + nx * to, b.y + ny * to)};
        }
    }

    /** The corners between the best lines of {@code sides}, or null without. */
    private static P[] corners(Side[] sides, int sign) {
        // Each side needs a parallel step before either end can move. Check all
        // four first so a weak last side costs no refinement of the other three.
        int[] strongest = new int[4];
        for (int i = 0; i < 4; i++) {
            strongest[i] = sides[i].strongest(sign);
            if (strongest[i] < 0) {
                return null;
            }
        }
        P[][] lines = new P[4][];
        for (int i = 0; i < 4; i++) {
            lines[i] = sides[i].best(sign, strongest[i]);
        }
        P[] corners = new P[4];
        for (int i = 0; i < 4; i++) {
            P[] one = lines[(i + 3) % 4];
            P[] two = lines[i];
            double ax = one[1].x - one[0].x;
            double ay = one[1].y - one[0].y;
            double bx = two[1].x - two[0].x;
            double by = two[1].y - two[0].y;
            double cross = ax * by - ay * bx;
            if (Math.abs(cross) < 1e-6) {
                return null;
            }
            double t = ((two[0].x - one[0].x) * by - (two[0].y - one[0].y) * bx) / cross;
            corners[i] = new P(one[0].x + t * ax, one[0].y + t * ay);
        }
        return corners;
    }

    /** The gray along the inside of a side: how much of it is dark, and how strong each rhythm is in it. */
    private static final class Track {
        private final double[][] in = new double[DEEP.length][];
        final double dark;
        /** The share of the rhythm of {@code i / 2.0} dark and as many light modules, the most at any depth. */
        private final double[] rhythm = new double[MOST_MODULES + 2];

        Track(GrayU8 view, P a, P b, int sign) {
            double length = P.distance(a, b);
            int n = (int) Math.max(ALONG, 3 * length);
            double nx = -(b.y - a.y) / length;
            double ny = (b.x - a.x) / length;
            double light = 0;
            for (double value : line(view, a, b, -1.5 * nx, -1.5 * ny, n, sign)) {
                light += value / n;
            }
            double most = Double.NEGATIVE_INFINITY;
            double share = 0;
            for (int i = 0; i < DEEP.length; i++) {
                in[i] = line(view, a, b, DEEP[i] * nx, DEEP[i] * ny, n, sign);
                double[] sorted = in[i].clone();
                Arrays.sort(sorted);
                double swing = sorted[(int) (0.9 * n)] - light;
                if (swing > most) {
                    most = swing;
                    int count = 0;
                    for (double value : sorted) {
                        count += value > light + swing / 2 ? 1 : 0;
                    }
                    share = count / (double) n;
                }
            }
            dark = share;
        }

        /** {@code n} values along the line from {@code a} to {@code b} moved by {@code dx} and {@code dy}, higher where it is darker. */
        private static double[] line(GrayU8 view, P a, P b, double dx, double dy, int n, int sign) {
            double[] line = new double[n];
            for (int i = 0; i < n; i++) {
                double t = (i + 0.5) / n;
                line[i] = -sign * GridPattern.gray(view, a.x + t * (b.x - a.x) + dx, a.y + t * (b.y - a.y) + dy);
            }
            return line;
        }

        /** Measures the rhythms up to that of {@code modules}. */
        Track rhythms(int modules) {
            for (double[] line : in) {
                double mean = 0;
                for (double value : line) {
                    mean += value / line.length;
                }
                double square = 1;
                for (double value : line) {
                    square += (value - mean) * (value - mean);
                }
                for (int i = LEAST_MODULES - 1; i <= Math.min(modules, MOST_MODULES) + 1; i++) {
                    // Goertzel: the power of one frequency, here of i / 2 waves along the line.
                    double turn = 2 * Math.cos(Math.PI * i / line.length);
                    double one = 0;
                    double two = 0;
                    for (double value : line) {
                        double next = value - mean + turn * one - two;
                        two = one;
                        one = next;
                    }
                    rhythm[i] = Math.max(rhythm[i], 2 * (one * one + two * two - turn * one * two) / (square * line.length));
                }
            }
            return this;
        }

        /** How strong the rhythm of a clock track of {@code size} modules is; the ends of the side may be half a module off. */
        double of(int size) {
            return Math.max(rhythm[size], Math.max(rhythm[size - 1], rhythm[size + 1]));
        }
    }

    /** A grid of one size on a copy of the frame. */
    private record Try(GridFit fit, int level, double module) {
    }

    /** Reads the symbol between {@code corners}, clockwise on the copy halved {@code level} times. */
    private boolean read(int level, P[] corners, int sign) {
        Track[] tracks = new Track[4];
        for (int i = 0; i < 4; i++) {
            tracks[i] = new Track(frame.copy(level), corners[i], corners[(i + 1) % 4], sign);
        }
        // The corner that is the top left of the symbol: the clock tracks are its top and right side, the L its bottom and left one.
        int first = -1;
        double most = APART;
        for (int i = 0; i < 4; i++) {
            double top = tracks[i].dark;
            double right = tracks[(i + 1) % 4].dark;
            double bottom = tracks[(i + 2) % 4].dark;
            double left = tracks[(i + 3) % 4].dark;
            // A shake along one clock track makes it nearly solid: the other still tells.
            double apart = (bottom + left - top - right) / 2;
            if (Math.min(bottom, left) >= SOLID && (top + right) / 2 <= BROKEN && apart > most) {
                most = apart;
                first = i;
            }
        }
        if (first < 0) {
            return false;
        }
        P[] at = new P[4];
        for (int i = 0; i < 4; i++) {
            at[i] = corners[(i + first) % 4];
        }
        List<Try> tries = tries(level, at, tracks[first], tracks[(first + 1) % 4], sign);
        for (Try one : tries) {
            one.fit.climb(copy(one.level, sign), 0.2 * one.module, 0.03 * one.module, false);
        }
        for (int i = 0; i < tries.size(); i++) {
            if (decode(tries.get(i), sign, false)) {
                return true;
            }
        }
        for (int i = 0; i < Math.min(THOROUGH, tries.size()); i++) {
            if (decode(tries.get(i), sign, true)) {
                return true;
            }
        }
        return false;
    }

    /** The grids of the sizes that the sides and the clock tracks may have, after a first climb, the best first. */
    private List<Try> tries(int level, P[] corners, Track top, Track right, int sign) {
        double wide = (P.distance(corners[0], corners[1]) + P.distance(corners[2], corners[3])) / 2;
        double high = (P.distance(corners[1], corners[2]) + P.distance(corners[3], corners[0])) / 2;
        top.rhythms((int) (wide * (1 << level) / SMALLEST));
        right.rhythms((int) (high * (1 << level) / SMALLEST));
        List<double[]> sizes = new ArrayList<>();
        for (int size = 0; size < DmPattern.count(); size++) {
            int width = DmPattern.width(size);
            int height = DmPattern.height(size);
            double across = wide / width;
            double down = high / height;
            if (Math.min(across, down) * (1 << level) >= SMALLEST && across <= 1.5 * down && down <= 1.5 * across) {
                sizes.add(new double[]{size, top.of(width) + right.of(height)});
            }
        }
        sizes.sort(Comparator.comparingDouble((double[] one) -> one[1]).reversed());
        List<Try> tries = new ArrayList<>();
        for (double[] one : sizes.subList(0, Math.min(SIZES, sizes.size()))) {
            int size = (int) one[0];
            int width = DmPattern.width(size);
            int height = DmPattern.height(size);
            double across = wide / width;
            double down = high / height;
            double module = Math.min(across, down);
            int on = level;
            while (on > 0 && module < FitFrame.MODULE / 2) {
                on--;
                module *= 2;
            }
            while (on < FitFrame.LEVELS - 1 && module >= FitFrame.MODULE) {
                on++;
                module /= 2;
            }
            double scale = (1 << level) / (double) (1 << on);
            P[] at = new P[4];
            for (int i = 0; i < 4; i++) {
                at[i] = P.mul(corners[i], scale);
            }
            P[] modules = {new P(0, 0), new P(width, 0), new P(width, height), new P(0, height)};
            GridFit fit = new GridFit(DmPattern.of(size), modules, at, -1);
            GrayU8 gray = copy(on, sign);
            if (fit.agreement(gray, true) < BEGIN) {
                continue;
            }
            fit.climb(gray, 0.6 * module, 0.15 * module, true);
            if (fit.agreement >= ROUGH) {
                tries.add(new Try(fit, on, module));
            }
        }
        tries.sort(Comparator.comparingDouble((Try one) -> one.fit.agreement).reversed());
        return tries.size() > PLAIN ? tries.subList(0, PLAIN) : tries;
    }

    private boolean decode(Try one, int sign, boolean thorough) {
        GridFit fit = one.fit;
        if (fit.agreement < SURE) {
            return false;
        }
        GrayU8 gray = copy(one.level, sign);
        Decoded decoded = thorough ? GridFit.thorough(gray, fit.pattern, fit.warp(), DmFit::content)
                : GridFit.plain(gray, fit.pattern, fit.warp(), DmFit::content);
        if (decoded == null) {
            return false;
        }
        List<ImagePoint> corners = FitFrame.corners(fit.warp(), fit.pattern.width, fit.pattern.height, one.level);
        found.add(new Found(decoded.text(), decoded.bytes(), corners, FitFrame.degrees(corners), decoded.details()));
        frame.take(corners);
        return true;
    }

    private static Decoded content(Bits bits) {
        Decoded decoded = DmDecoder.decodeContent(bits);
        return decoded == null || decoded.text().isBlank() ? null : decoded;
    }
}
