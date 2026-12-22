/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.P;
import io.github.kamilkrzywanski.barleader.locate.dm.QrConcentric.Ring;
import io.github.kamilkrzywanski.barleader.locate.dm.QrDetector.FinderSet;
import io.github.kamilkrzywanski.barleader.locate.dm.QrDetector.Found;
import io.github.kamilkrzywanski.barleader.locate.dm.QrDetector.Grid;

import java.util.ArrayList;
import java.util.List;

/**
 * QR Codes read from the gray image, where blur, glare, a shadow or bent paper leaves a black matrix that does
 * not decode. The finder patterns come from several matrices together: that of the traces, and thresholds with a
 * small window on reduced copies, where the light ring that blur fills shows again; the gray is searched for a
 * third beside two. The corners of the grid then climb to where the gray agrees best with the patterns every
 * symbol has ({@link QrPattern}), the grid bends onto the modules ({@link GridMesh}), and what the modules lend
 * each other in a blur is taken back ({@link GridUnblur}). The error correction decides whether it is a symbol.
 *
 * <p>On our sets this reads 99 more QR codes in fast mode with findAll and none wrong, most of them blurred, under
 * bright spots and damaged ones of BoofCV and photos out of focus of Dubska in BarBeR. A blur wider than about a module
 * each way leaves too little of the modules.
 */
public final class QrFit {
    /** The thresholds whose finder patterns are added: how many times the frame is halved and the radius of the window around a pixel. */
    private static final int[][] THRESHOLDS = {{2, 5}, {3, 8}};
    /** The least shorter side of a copy worth a threshold. */
    private static final int LEAST_SIDE = 80;
    /** The most sets of three and pairs of finder patterns tried. */
    private static final int MOST_SETS = 24;
    private static final int MOST_PAIRS = 40;
    /** The most finder patterns read alone, and the most modules from one to a second along a side. */
    private static final int MOST_SINGLES = 8;
    private static final int FARTHEST_SECOND = 60;
    /** How well the gray has to show a third finder beside a pair. */
    private static final double THIRD = 0.6;
    /** The most modules a third finder is looked for off its place. */
    private static final double FARTHEST = 16;
    /** How well the patterns of a symbol have to agree before its corners climb, and before it is decoded. */
    private static final double ROUGH = 0.5;
    private static final double LEAST = 0.7;

    private final FitFrame frame;
    private final List<Found> found = new ArrayList<>();
    private final boolean all;

    /** Whether the one symbol asked for is read. */
    private boolean done() {
        return !all && !found.isEmpty();
    }

    private QrFit(GrayU8 gray, List<List<ImagePoint>> read, boolean all) {
        this.all = all;
        frame = new FitFrame(gray, read);
    }

    /** The QR Codes of {@code gray}, whose trace matrix is {@code matrix}, that have no finder in the corners of a symbol already {@code read}; only the first without {@code all}. */
    public static List<Found> read(GrayU8 gray, TraceMatrix matrix, List<List<ImagePoint>> read, boolean all) {
        if (gray.width < 21 || gray.height < 21) {
            return List.of();
        }
        QrFit fit = new QrFit(gray, read, all);
        List<Ring> rings = fit.rings(matrix);
        fit.sets(rings);
        fit.pairs(rings);
        fit.singles(rings);
        return fit.found;
    }

    /** The finder patterns the matrix of the frame, that of the halved frame and {@link #THRESHOLDS} show, each once, outside the symbols read. */
    private List<Ring> rings(TraceMatrix matrix) {
        List<Ring> rings = new ArrayList<>();
        FitFrame.add(rings, matrix.rings(), 0);
        int side = Math.min(frame.gray.width, frame.gray.height);
        if (side / 2 >= LEAST_SIDE) {
            FitFrame.add(rings, QrDetector.findFinderPatterns(DmBinarizer.blackMatrix(frame.copy(1)), true), 1);
        }
        // On a small frame the symbols are small as well: both thresholds move to larger copies.
        int larger = 0;
        while (larger < 2 && side / (8 >> larger) < LEAST_SIDE) {
            larger++;
        }
        for (int[] threshold : THRESHOLDS) {
            int level = threshold[0] - larger;
            FitFrame.add(rings, QrDetector.findFinderPatterns(FitFrame.belowMean(frame.copy(level), threshold[1]), true), level);
        }
        rings.removeIf(frame::used);
        return rings;
    }

    private void sets(List<Ring> rings) {
        int tried = 0;
        for (FinderSet set : QrDetector.generateSets(new ArrayList<>(rings))) {
            if (frame.used(set.bl()) || frame.used(set.tl()) || frame.used(set.tr())) {
                continue;
            }
            if (done() || ++tried > MOST_SETS) {
                return;
            }
            read(set);
        }
    }

    private void pairs(List<Ring> rings) {
        List<Ring> left = new ArrayList<>(rings);
        left.removeIf(frame::used);
        left.sort((a, b) -> Double.compare(b.size, a.size));
        int tried = 0;
        for (int i = 0; i < left.size(); i++) {
            for (int j = i + 1; j < left.size(); j++) {
                Ring a = left.get(i);
                Ring b = left.get(j);
                double modules = P.distance(a.point(), b.point()) / ((a.size + b.size) / 14);
                if (a.size > 1.5 * b.size || modules < 13 || modules > 120 || frame.used(a) || frame.used(b)) {
                    continue;
                }
                if (done() || ++tried > MOST_PAIRS) {
                    return;
                }
                pair(a, b);
            }
        }
    }

    /** Reads the finder patterns left as the only one a symbol shows: the gray tells how each is turned and whether another lies along one of its sides. */
    private void singles(List<Ring> rings) {
        List<Ring> left = new ArrayList<>(rings);
        left.removeIf(frame::used);
        left.sort((a, b) -> Double.compare(b.size, a.size));
        for (Ring ring : left.subList(0, Math.min(MOST_SINGLES, left.size()))) {
            if (done()) {
                return;
            }
            if (!frame.used(ring)) {
                single(ring);
            }
        }
    }

    private void single(Ring ring) {
        int level = FitFrame.level(ring.size / 7);
        GrayU8 gray = frame.copy(level);
        double scale = 1.0 / (1 << level);
        double x = ring.x * scale;
        double y = ring.y * scale;
        double best = 0;
        double module = 0;
        double angle = 0;
        for (double size : new double[]{0.85, 1, 1.18}) {
            for (int turn = 0; turn < 12; turn++) {
                double at = Math.toRadians(7.5 * turn);
                double here = QrPattern.finder(gray, x, y, size * ring.size / 7 * scale * Math.cos(at), size * ring.size / 7 * scale * Math.sin(at));
                if (here > best) {
                    best = here;
                    module = size * ring.size / 7 * scale;
                    angle = at;
                }
            }
        }
        if (best < THIRD) {
            return;
        }
        List<Third> seconds = new ArrayList<>(4);
        for (int way = 0; way < 4; way++) {
            double cos = module * Math.cos(angle + way * Math.PI / 2);
            double sin = module * Math.sin(angle + way * Math.PI / 2);
            double most = THIRD;
            Ring second = null;
            for (int along = 12; along <= FARTHEST_SECOND; along++) {
                int aside = 1 + along / 6;
                for (int off = -aside; off <= aside; off++) {
                    double u = x + along * cos - off * sin;
                    double v = y + along * sin + off * cos;
                    if (u < 0 || v < 0 || u >= gray.width || v >= gray.height) {
                        continue;
                    }
                    double here = QrPattern.finder(gray, u, v, cos, sin);
                    if (here > most) {
                        most = here;
                        second = new Ring(u / scale, v / scale, 7 * module / scale);
                    }
                }
            }
            if (second != null) {
                seconds.add(new Third(second, most, 0));
            }
        }
        seconds.sort((a, b) -> Double.compare(b.agreement, a.agreement));
        Ring first = new Ring(ring.x, ring.y, 7 * module / scale);
        for (Third second : seconds) {
            pair(first, second.ring);
            if (frame.used(ring)) {
                return;
            }
        }
    }

    /** A third finder and what {@code a} and {@code b} are beside it: along a side with the first or the second as the corner, or across. */
    private record Third(Ring ring, double agreement, int corner) {
    }

    /** Reads {@code a} and {@code b} as two finders of one symbol, with a third the gray shows where one belongs. */
    private void pair(Ring a, Ring b) {
        P side = P.sub(b.point(), a.point());
        P down = new P(-side.y, side.x);
        double size = (a.size + b.size) / 2;
        P middle = P.mul(P.add(a.point(), b.point()), 0.5);
        P halfDown = P.mul(down, 0.5);
        P slant = P.mul(P.sub(side, down), 0.5);
        List<Third> thirds = new ArrayList<>(6);
        third(thirds, P.add(a.point(), down), side, size, 0);
        third(thirds, P.sub(a.point(), down), side, size, 0);
        third(thirds, P.add(b.point(), down), side, size, 1);
        third(thirds, P.sub(b.point(), down), side, size, 1);
        third(thirds, P.add(middle, halfDown), slant, size, 2);
        third(thirds, P.sub(middle, halfDown), slant, size, 2);
        thirds.sort((x, y) -> Double.compare(y.agreement, x.agreement));
        for (Third third : thirds.subList(0, Math.min(2, thirds.size()))) {
            Ring corner = third.corner == 0 ? a : third.corner == 1 ? b : third.ring;
            Ring one = third.corner == 0 ? b : a;
            Ring two = third.corner == 2 ? b : third.ring;
            boolean clockwise = P.cross(P.sub(one.point(), corner.point()), P.sub(two.point(), corner.point())) > 0;
            if (read(clockwise ? new FinderSet(two, corner, one) : new FinderSet(one, corner, two))) {
                return;
            }
        }
    }

    /** Adds the place within a third of a side around {@code at} where the gray shows a finder best, its sides along {@code along}. */
    private void third(List<Third> out, P at, P along, double size, int corner) {
        int level = FitFrame.level(size / 7);
        GrayU8 gray = frame.copy(level);
        double scale = 1.0 / (1 << level);
        double x = at.x * scale;
        double y = at.y * scale;
        if (x < 0 || y < 0 || x >= gray.width || y >= gray.height) {
            return;
        }
        double module = size / 7 * scale;
        double side = Math.hypot(along.x, along.y);
        double cos = along.x / side * module;
        double sin = along.y / side * module;
        double reach = Math.min(FARTHEST, side * scale / module / 3);
        double best = -1;
        double right = 0;
        double below = 0;
        for (double j = -reach; j <= reach; j++) {
            for (double i = -reach; i <= reach; i++) {
                double here = QrPattern.finder(gray, x + i * cos - j * sin, y + i * sin + j * cos, cos, sin);
                if (here > best) {
                    best = here;
                    right = i;
                    below = j;
                }
            }
        }
        for (double step = 0.5; step > 0.2; step /= 2) {
            for (int[] way : new int[][]{{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                double i = right + way[0] * step;
                double j = below + way[1] * step;
                double here = QrPattern.finder(gray, x + i * cos - j * sin, y + i * sin + j * cos, cos, sin);
                if (here > best) {
                    best = here;
                    right = i;
                    below = j;
                }
            }
        }
        if (best >= THIRD) {
            out.add(new Third(new Ring((x + right * cos - below * sin) / scale, (y + right * sin + below * cos) / scale, size), best, corner));
        }
    }

    private boolean read(FinderSet set) {
        double size = (set.bl().size + set.tl().size + set.tr().size) / 21;
        int level = FitFrame.level(size);
        double scale = 1.0 / (1 << level);
        Found hit = read(frame.copy(level), P.mul(set.tl().point(), scale), P.mul(set.tr().point(), scale), P.mul(set.bl().point(), scale), size * scale);
        if (hit == null) {
            return false;
        }
        List<ImagePoint> corners = new ArrayList<>(4);
        for (ImagePoint corner : hit.corners()) {
            corners.add(new ImagePoint(corner.x() / scale, corner.y() / scale));
        }
        found.add(new Found(hit.text(), hit.bytes(), List.copyOf(corners), hit.orientationDegrees(), hit.details()));
        frame.take(corners);
        return true;
    }

    /** The symbol whose finders are in the middle of {@code tl}, {@code tr} and {@code bl}, with modules of about {@code module} pixels. */
    private static Found read(GrayU8 gray, P tl, P tr, P bl, double module) {
        double side = (P.distance(tl, tr) + P.distance(tl, bl)) / 2 / module + 7;
        int nearest = (int) Math.round((side - 17) / 4) * 4 + 17;
        List<GridFit> tries = new ArrayList<>(3);
        for (int dimension = Math.max(21, nearest - 4); dimension <= Math.min(177, nearest + 4); dimension += 4) {
            GridFit corners = farCorner(gray, QrPattern.of(dimension), tl, tr, bl);
            if (corners.agreement >= ROUGH) {
                corners.climb(gray, 0.7 * module, 0.3 * module, true);
                tries.add(corners);
            }
        }
        tries.sort((a, b) -> Double.compare(b.agreement, a.agreement));
        for (GridFit corners : tries.subList(0, Math.min(2, tries.size()))) {
            corners.climb(gray, 0.25 * module, 0.03 * module, false);
            if (corners.agreement >= LEAST) {
                int d = corners.pattern.width;
                P[] outline = QrDetector.corners(corners.warp(), d);
                Found hit = GridFit.decode(gray, corners.pattern, corners.warp(), bits -> QrDetector.decode(new Grid(bits, outline)));
                if (hit == null && corners.agreement >= 0.9) {
                    hit = GridFit.retry(gray, corners.pattern, corners.warp(),
                            (bits, weak) -> QrDetector.decode(new Grid(bits, outline), weak));
                }
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    /** The corners with the far one where the patterns agree best: on a symbol seen at an angle it is off the parallelogram the finders span. */
    private static GridFit farCorner(GrayU8 gray, GridPattern pattern, P tl, P tr, P bl) {
        P across = P.sub(tr, tl);
        P down = P.sub(bl, tl);
        double step = 1.0 / Math.max(4, (pattern.width - 7) / 3);
        double far = pattern.width - 3.5;
        P[] modules = {new P(3.5, 3.5), new P(far, 3.5), new P(far, far), new P(3.5, far)};
        GridFit best = null;
        for (double i = -0.3; i <= 0.45; i += step) {
            for (double j = -0.3; j <= 0.45; j += step) {
                P br = P.add(tl, P.add(P.mul(across, 1 + i), P.mul(down, 1 + j)));
                // The far corner has no finder to hold it.
                GridFit here = new GridFit(pattern, modules, new P[]{new P(tl.x, tl.y), new P(tr.x, tr.y), br, new P(bl.x, bl.y)}, 2);
                here.agreement = here.agreement(gray, true);
                if (best == null || here.agreement > best.agreement) {
                    best = here;
                }
            }
        }
        return best;
    }
}
