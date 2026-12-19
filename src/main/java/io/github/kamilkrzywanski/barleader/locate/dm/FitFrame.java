/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.image.BoxMean;
import io.github.kamilkrzywanski.barleader.image.Geometry;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Bits;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.P;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Warp;
import io.github.kamilkrzywanski.barleader.locate.dm.QrConcentric.Ring;

import java.util.ArrayList;
import java.util.List;

/** The frame {@link QrFit}, {@link DmFit} and {@link AztecFit} read from: its halved copies, and the symbols already read on it. */
final class FitFrame {
    /** How many copies there are, the frame itself among them. */
    static final int LEVELS = 6;
    /** A module spans fewer pixels than this on the copy a symbol is fitted on, and at least half as many when the frame has them. */
    static final double MODULE = 6;

    final GrayU8 gray;
    private final GrayU8[] copies = new GrayU8[LEVELS];
    private final List<List<ImagePoint>> read;

    /** {@code read} are the corners of the symbols read before. */
    FitFrame(GrayU8 gray, List<List<ImagePoint>> read) {
        this.gray = gray;
        this.read = new ArrayList<>(read);
        copies[0] = gray;
    }

    /** The frame halved {@code level} times. */
    GrayU8 copy(int level) {
        if (copies[level] == null) {
            copies[level] = Geometry.boxDownscaled(gray, 1 << level).image();
        }
        return copies[level];
    }

    /** The pixels darker than the mean of those out to {@code radius} each way. */
    static Bits belowMean(GrayU8 gray, int radius) {
        GrayU8 mean = new GrayU8(gray.width, gray.height);
        BoxMean.mean(gray, mean, radius);
        Bits bits = new Bits(gray.width, gray.height);
        for (int y = 0; y < gray.height; y++) {
            int at = gray.startIndex + y * gray.stride;
            int from = mean.startIndex + y * mean.stride;
            int to = y * bits.stride;
            for (int x = 0; x < gray.width; x++) {
                if ((gray.data[at + x] & 255) < (mean.data[from + x] & 255) - 1) {
                    bits.words[to + (x >>> 6)] |= 1L << x;
                }
            }
        }
        return bits;
    }

    /** How many times the frame is halved for modules of {@code module} pixels to be read from it. */
    static int level(double module) {
        int level = 0;
        while (level < LEVELS - 1 && module / (1 << level) >= MODULE) {
            level++;
        }
        return level;
    }

    /** Whether {@code x}, {@code y} of the frame lies in a symbol read. */
    boolean used(double x, double y) {
        for (List<ImagePoint> corners : read) {
            boolean in = false;
            for (int i = 0; i < corners.size(); i++) {
                ImagePoint a = corners.get(i);
                ImagePoint b = corners.get((i + 1) % corners.size());
                if (a.y() > y != b.y() > y && x < (b.x() - a.x()) * (y - a.y()) / (b.y() - a.y()) + a.x()) {
                    in = !in;
                }
            }
            if (in) {
                return true;
            }
        }
        return false;
    }

    boolean used(Ring ring) {
        return used(ring.x, ring.y);
    }

    /** Counts the symbol between {@code corners} as read. */
    void take(List<ImagePoint> corners) {
        read.add(corners);
    }

    /** The corners in the frame, clockwise from its top left, of a symbol of {@code width} by {@code height} modules under {@code warp} on the copy {@code level}. */
    static List<ImagePoint> corners(Warp warp, int width, int height, int level) {
        List<ImagePoint> corners = new ArrayList<>(4);
        for (int[] corner : new int[][]{{0, 0}, {width, 0}, {width, height}, {0, height}}) {
            P p = warp.apply(corner[0], corner[1]);
            corners.add(new ImagePoint(p.x * (1 << level), p.y * (1 << level)));
        }
        return List.copyOf(corners);
    }

    /** The whole degrees from 0 to 359 of the top side between {@code corners}. */
    static int degrees(List<ImagePoint> corners) {
        ImagePoint from = corners.get(0);
        ImagePoint to = corners.get(1);
        return Math.floorMod((int) Math.round(Math.toDegrees(Math.atan2(to.y() - from.y(), to.x() - from.x()))), 360);
    }

    /** Adds to {@code rings} those of {@code more}, found on the frame halved {@code level} times, that it has none like. */
    static void add(List<Ring> rings, List<Ring> more, int level) {
        int factor = 1 << level;
        for (Ring ring : more) {
            Ring at = new Ring(ring.x * factor, ring.y * factor, ring.size * factor);
            boolean known = false;
            for (Ring other : rings) {
                known |= Math.hypot(other.x - at.x, other.y - at.y) < other.size / 4
                        && at.size < 1.5 * other.size && other.size < 1.5 * at.size;
            }
            if (!known) {
                rings.add(at);
            }
        }
    }
}
