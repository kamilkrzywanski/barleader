/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Bits;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.P;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Warp;
import io.github.kamilkrzywanski.barleader.locate.dm.QrConcentric.Ring;
import io.github.kamilkrzywanski.barleader.locate.dm.QrDetector.Found;
import io.github.kamilkrzywanski.barleader.locate.dm.QrDetector.Grid;

import java.util.ArrayList;
import java.util.List;

/**
 * A QR Code read from two of its finder patterns: a scratch, a stain or glare on the third leaves the
 * detector, which wants three, without a set to try. The squares of the two give the direction of the
 * modules, and the four corners of each a homography of the whole symbol. It is close beside the two
 * finders and may be modules off at the far side, so what is left of the third finder and then the
 * alignment patterns, the nearest first, are looked for around where it puts them, each as the place whose
 * modules agree best with the pattern, and the homography is fitted again with those found. The third
 * finder may also lie outside the image.
 *
 * <p>With the trace on the halved frame ({@code Scan}) this reads 89 more QR codes on our sets in fast mode
 * with findAll and none wrong, most of them in the damaged, glare, monitor and bright spots sets of BoofCV
 * and on the photos of Dubska in BarBeR: the timing patterns, the format bits and the error correction
 * reject the pairs that are no symbol.
 */
final class QrPair {
    /** The most finders with a square that are paired, the largest first. */
    private static final int MOST_FINDERS = 12;
    /** The larger finder may be this many times the smaller. */
    private static final double SIZES = 1.6;
    /** The share of the modules of the third finder, with the light frame around it, that have to agree for it to count. */
    private static final double THIRD = 0.8;
    /** The same for an alignment pattern. */
    private static final double ALIGNMENT = 0.88;
    /** The largest share of the timing patterns that may disagree before a grid is not decoded. */
    private static final double TIMING = 0.3;
    /** The largest share before a grid is not bent onto the edges of its modules either. */
    private static final double BENT = 0.4;
    /** How far the squares of two finders of one symbol may be turned apart, in degrees. */
    private static final double TURNED = 15;
    /** The most pairs whose third finder is looked for on one matrix. */
    private static final int MOST_PAIRS = 24;

    private QrPair() {
    }

    /** A finder with the corners of the square through the middle of its dark ring, three modules from its centre each way. */
    private record Finder(Ring ring, P[] corners, double module) {
    }

    /** {@code rings} that no symbol read so far uses, in pairs. */
    static List<Found> read(Bits bits, List<Ring> rings) {
        List<Finder> finders = new ArrayList<>();
        for (Ring ring : rings) {
            P[] corners = QrConcentric.corners(bits, ring.x, ring.y, (int) ring.size, 2);
            if (corners != null) {
                double around = 0;
                for (int i = 0; i < 4; i++) {
                    around += P.distance(corners[i], corners[(i + 1) % 4]);
                }
                finders.add(new Finder(ring, corners, around / 24));
            }
        }
        if (finders.size() < 2) {
            return List.of();
        }
        finders.sort((a, b) -> Double.compare(b.module, a.module));
        while (finders.size() > MOST_FINDERS) {
            finders.remove(finders.size() - 1);
        }
        List<Found> found = new ArrayList<>();
        int tried = 0;
        boolean[] used = new boolean[finders.size()];
        for (int i = 0; i < finders.size(); i++) {
            for (int j = i + 1; j < finders.size() && !used[i]; j++) {
                if (used[j] || finders.get(i).module > SIZES * finders.get(j).module
                        || off(finders.get(i), side(finders.get(j))) > TURNED) {
                    continue;
                }
                if (++tried > MOST_PAIRS) {
                    return found;
                }
                Found hit = read(bits, finders.get(i), finders.get(j));
                if (hit != null) {
                    found.add(hit);
                    used[i] = true;
                    used[j] = true;
                }
            }
        }
        return found;
    }

    private static Found read(Bits bits, Finder one, Finder two) {
        P between = P.sub(two.ring.point(), one.ring.point());
        double module = (one.module + two.module) / 2;
        double apart = Math.hypot(between.x, between.y) / module;
        // How far the line between the finders is off the sides of their squares, 0 to 45 degrees.
        double off = (off(one, between) + off(two, between)) / 2;
        if (off < 22.5) {
            if (apart < 21 - 7 - 3 || apart > 177 - 7 + 20) {
                return null;
            }
            Found hit = beside(bits, one, two, module);
            return hit != null ? hit : beside(bits, two, one, module);
        }
        double side = apart / Math.sqrt(2) + 7;
        if (side < 21 - 3 || side > 177 + 10) {
            return null;
        }
        int nearest = nearest(side);
        for (int dimension : new int[]{nearest, side > nearest ? nearest + 4 : nearest - 4}) {
            if (dimension >= 21 && dimension <= 177) {
                Found hit = across(bits, one, two, dimension);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private static int nearest(double side) {
        return (int) Math.round((side - 17) / 4) * 4 + 17;
    }

    private static P side(Finder finder) {
        return P.sub(finder.corners[1], finder.corners[0]);
    }

    /** How far {@code direction} is off the nearest side of the square of {@code finder}, 0 to 45 degrees. */
    private static double off(Finder finder, P direction) {
        P side = side(finder);
        double angle = Math.atan2(direction.y, direction.x) - Math.atan2(side.y, side.x);
        double degrees = Math.toDegrees(angle) % 90;
        degrees = degrees < 0 ? degrees + 90 : degrees;
        return Math.min(degrees, 90 - degrees);
    }

    /** {@code a} and {@code b} on one side of the symbol, which lies clockwise of the way from one to the other. */
    private static Found beside(Bits bits, Finder a, Finder b, double module) {
        P along = P.sub(b.ring.point(), a.ring.point());
        P down = new P(-along.y, along.x);
        P[] cornersA = ordered(a, along, down);
        P[] cornersB = ordered(b, along, down);
        // The timing pattern runs between the corners that face each other, from the middle of one
        // dark module to the middle of another: a change of colour for each module.
        P from = cornersA[2];
        P to = cornersB[3];
        double length = P.distance(from, to) / module;
        int changes = changes(bits, from, to, (int) Math.ceil(length * 8));
        int byLength = nearest(length + 13);
        int dimension = changes % 4 == 0 && Math.abs(changes + 13 - byLength) <= 4 ? changes + 13 : byLength;
        if (dimension < 21 || dimension > 177 || Math.abs(changes - (dimension - 13)) > Math.max(3, (dimension - 13) / 4)) {
            return null;
        }
        Found hit = besides(bits, a, b, cornersA, cornersB, dimension);
        if (hit == null && dimension != byLength) {
            hit = besides(bits, a, b, cornersA, cornersB, byLength);
        }
        return hit;
    }

    private static Found besides(Bits bits, Finder a, Finder b, P[] cornersA, P[] cornersB, int d) {
        Fit fit = new Fit(d);
        fit.finder(3.5, 3.5, cornersA);
        fit.finder(d - 3.5, 3.5, cornersB);
        Warp warp = fit.warp();
        if (warp == null) {
            return null;
        }
        Place left = third(bits, warp, 3.5, d - 3.5, d);
        Place right = third(bits, warp, d - 3.5, d - 3.5, d);
        // The third finder is below the first, which is then the top left one, or below the second.
        Found hit = null;
        for (boolean first : left.score >= right.score ? new boolean[]{true, false} : new boolean[]{false, true}) {
            Fit turned = new Fit(d);
            if (first) {
                turned.finder(3.5, 3.5, cornersA);
                turned.finder(d - 3.5, 3.5, cornersB);
                hit = decode(bits, turned, left, d);
            } else {
                // The second is the top left one: a quarter turn back.
                turned.finder(3.5, d - 3.5, turn(cornersA, 1));
                turned.finder(3.5, 3.5, turn(cornersB, 1));
                hit = decodeAt(bits, turned, right, d - 3.5, 3.5, d);
            }
            if (hit != null) {
                return hit;
            }
        }
        return null;
    }

    private static Found across(Bits bits, Finder a, Finder c, int d) {
        // The sides of the square: the two directions of the first finder's square the line to the other lies between.
        P line = P.sub(c.ring.point(), a.ring.point());
        double angle = Math.atan2(line.y, line.x);
        P along = new P(Math.cos(angle - Math.PI / 4), Math.sin(angle - Math.PI / 4));
        P down = new P(-along.y, along.x);
        P[] cornersA = ordered(a, along, down);
        P[] cornersC = ordered(c, along, down);
        Fit fit = new Fit(d);
        fit.finder(3.5, 3.5, cornersA);
        fit.finder(d - 3.5, d - 3.5, cornersC);
        Warp warp = fit.warp();
        if (warp == null) {
            return null;
        }
        Place right = third(bits, warp, d - 3.5, 3.5, d);
        Place left = third(bits, warp, 3.5, d - 3.5, d);
        for (boolean first : right.score >= left.score ? new boolean[]{true, false} : new boolean[]{false, true}) {
            Fit turned = new Fit(d);
            if (first) {
                // Top left is between them clockwise: the first finder is the bottom left one.
                turned.finder(3.5, d - 3.5, turn(cornersA, 1));
                turned.finder(d - 3.5, 3.5, turn(cornersC, 1));
                Found hit = decodeAt(bits, turned, right, 3.5, 3.5, d);
                if (hit != null) {
                    return hit;
                }
            } else {
                // The first finder is the top right one.
                turned.finder(d - 3.5, 3.5, turn(cornersA, 3));
                turned.finder(3.5, d - 3.5, turn(cornersC, 3));
                Found hit = decodeAt(bits, turned, left, 3.5, 3.5, d);
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    private static Found decode(Bits bits, Fit fit, Place third, int d) {
        return decodeAt(bits, fit, third, 3.5, d - 3.5, d);
    }

    private static Found decodeAt(Bits bits, Fit fit, Place third, double u, double v, int d) {
        if (third.score >= THIRD) {
            fit.add(u, v, third.at, 4);
        }
        Warp warp = fit.warp();
        if (warp == null) {
            return null;
        }
        // The alignment patterns nearest to a finder first: each one found corrects where the next is looked for.
        for (double[] centre : alignments(d, u, v, third.score >= THIRD)) {
            Place place = best(bits, warp, centre[0], centre[1], centre[2] < 8 ? 1 : 2, 2, true);
            if (place.score >= ALIGNMENT) {
                fit.add(centre[0], centre[1], place.at, 2);
                Warp better = fit.warp();
                warp = better == null ? warp : better;
            }
        }
        Grid grid = QrDetector.sampleClipped(bits, d, warp);
        double off = grid == null ? 1 : timingOff(grid.bits(), d);
        Found hit = off > TIMING ? null : QrDetector.decode(grid);
        if (hit == null && off < BENT) {
            Grid bent = QrDetector.sampleRefined(bits, d, warp, true);
            hit = bent == null || timingOff(bent.bits(), d) > TIMING ? null : QrDetector.decode(bent);
        }
        return hit;
    }

    /** The centres of the alignment patterns of a symbol {@code d} modules a side and their distance from the nearest finder known, the nearest first. */
    private static List<double[]> alignments(int d, double u, double v, boolean third) {
        int[] centres = QrDecoder.alignmentCenters((d - 17) / 4);
        List<double[]> out = new ArrayList<>();
        int last = centres.length == 0 ? 0 : centres[centres.length - 1];
        for (int y : centres) {
            for (int x : centres) {
                if (x == 6 && (y == 6 || y == last) || y == 6 && x == last) {
                    continue;
                }
                double near = Double.MAX_VALUE;
                for (double[] finder : new double[][]{{3.5, 3.5}, {d - 3.5, 3.5}, {3.5, d - 3.5}}) {
                    if (third || finder[0] != u || finder[1] != v) {
                        near = Math.min(near, Math.hypot(x + 0.5 - finder[0], y + 0.5 - finder[1]));
                    }
                }
                out.add(new double[]{x + 0.5, y + 0.5, near});
            }
        }
        out.sort((a, b) -> Double.compare(a[2], b[2]));
        return out;
    }

    private static double timingOff(Bits bits, int d) {
        int off = 0;
        for (int i = 8; i < d - 8; i++) {
            off += bits.get(i, 6) != (i % 2 == 0) ? 1 : 0;
            off += bits.get(6, i) != (i % 2 == 0) ? 1 : 0;
        }
        return off / (2.0 * (d - 16));
    }

    private static int changes(Bits bits, P from, P to, int steps) {
        int changes = 0;
        Boolean colour = null;
        int run = 0;
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            P at = new P(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t);
            if (!bits.isIn(at)) {
                return 0;
            }
            boolean dark = bits.get(at);
            if (colour == null) {
                colour = dark;
            } else if (dark != colour) {
                run++;
                if (run >= 2) {
                    changes++;
                    colour = dark;
                    run = 0;
                }
            } else {
                run = 0;
            }
        }
        return changes;
    }

    /** The corners of a finder as top left, top right, bottom right, bottom left, where right is along {@code along} and down along {@code down}. */
    private static P[] ordered(Finder finder, P along, P down) {
        P[] out = new P[4];
        double best = -Double.MAX_VALUE;
        int first = 0;
        P centre = finder.ring.point();
        for (int i = 0; i < 4; i++) {
            P corner = P.sub(finder.corners[i], centre);
            double towards = -(corner.x * along.x + corner.y * along.y) - (corner.x * down.x + corner.y * down.y);
            if (towards > best) {
                best = towards;
                first = i;
            }
        }
        P a = P.sub(finder.corners[(first + 1) % 4], finder.corners[first]);
        P b = P.sub(finder.corners[(first + 3) % 4], finder.corners[first]);
        boolean forward = a.x * b.y - a.y * b.x > 0;
        for (int i = 0; i < 4; i++) {
            out[i] = finder.corners[(first + (forward ? i : 4 - i)) % 4];
        }
        return out;
    }

    /** The corners of a finder named after the symbol is seen turned by {@code quarters}: the corner that was top right is top left after one. */
    private static P[] turn(P[] corners, int quarters) {
        P[] out = new P[4];
        for (int i = 0; i < 4; i++) {
            out[i] = corners[(i + quarters) % 4];
        }
        return out;
    }

    private record Place(P at, double score) {
    }

    private static Place third(Bits bits, Warp warp, double u, double v, int d) {
        return best(bits, warp, u, v, Math.min(8, Math.max(3, d / 7)), 4, false);
    }

    /**
     * Where around module position {@code u}, {@code v} the modules agree best with a finder pattern, or
     * with an alignment pattern: out to {@code reach} modules each way, in steps of a quarter, the nearest of equals.
     */
    private static Place best(Bits bits, Warp warp, double u, double v, double reach, int half, boolean alignment) {
        P centre = warp.apply(u, v);
        P right = warp.apply(u + 1, v);
        P below = warp.apply(u, v + 1);
        P across = P.sub(right, centre);
        P down = P.sub(below, centre);
        Place best = new Place(centre, 0);
        double bestRank = -1;
        int steps = (int) (reach * 4);
        int size = 2 * half + 1;
        for (int j = -steps; j <= steps; j++) {
            for (int i = -steps; i <= steps; i++) {
                double cx = centre.x + across.x * i / 4 + down.x * j / 4;
                double cy = centre.y + across.y * i / 4 + down.y * j / 4;
                int agree = 0;
                for (int y = -half; y <= half; y++) {
                    for (int x = -half; x <= half; x++) {
                        int ring = Math.max(Math.abs(x), Math.abs(y));
                        boolean dark = alignment ? ring != 1 : ring <= 1 || ring == 3;
                        P at = new P(cx + across.x * x + down.x * y, cy + across.y * x + down.y * y);
                        if (bits.isIn(at) && bits.get(at) == dark) {
                            agree++;
                        }
                    }
                }
                double score = agree / (double) (size * size);
                double rank = score - 0.01 * Math.hypot(i, j) / 4;
                if (rank > bestRank) {
                    bestRank = rank;
                    best = new Place(new P(cx, cy), score);
                }
            }
        }
        return best;
    }

    /** A homography from modules to pixels, fitted to weighed points by least squares. */
    private static final class Fit {
        private final double side;
        private final List<double[]> points = new ArrayList<>();

        Fit(double side) {
            this.side = side;
        }

        void finder(double u, double v, P[] corners) {
            add(u - 3, v - 3, corners[0], 1);
            add(u + 3, v - 3, corners[1], 1);
            add(u + 3, v + 3, corners[2], 1);
            add(u - 3, v + 3, corners[3], 1);
        }

        void add(double u, double v, P at, double weight) {
            points.add(new double[]{u, v, at.x, at.y, weight});
        }

        Warp warp() {
            return Warp.fit(points, side);
        }
    }
}
