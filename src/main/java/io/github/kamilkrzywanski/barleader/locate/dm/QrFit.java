/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import static io.github.kamilkrzywanski.barleader.locate.dm.QrPattern.QUIET;

import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.image.BoxMean;
import io.github.kamilkrzywanski.barleader.image.Geometry;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Bits;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.P;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Warp;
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
 * symbol has ({@link QrPattern}), the grid bends onto the modules ({@link QrMesh}), and what the modules lend
 * each other in a blur is taken back ({@link QrUnblur}). The error correction decides whether it is a symbol.
 *
 * <p>On our sets this reads 99 more QR codes in fast mode with findAll and none wrong, most of them blurred, under
 * bright spots and damaged ones of BoofCV and photos out of focus of Dubska in BarBeR. A blur wider than about a module
 * each way leaves too little of the modules.
 */
public final class QrFit {
    /** A module spans fewer pixels than this on the copy a symbol is fitted on, when the frame has so many. */
    private static final double MODULE = 6;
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

    /**
     * How many modules each way the light is taken from before the blur is taken out: so many that the modules themselves
     * hardly change it, as a mean over few takes a part of the blur away that no blur then explains, and few for a shadow.
     */
    private static final int[] LIGHT = {25, 6};

    private final GrayU8[] copies = new GrayU8[6];
    private final List<List<ImagePoint>> read;
    private final List<Found> found = new ArrayList<>();
    private final boolean all;

    /** Whether the one symbol asked for is read. */
    private boolean done() {
        return !all && !found.isEmpty();
    }

    private QrFit(GrayU8 gray, List<List<ImagePoint>> read, boolean all) {
        this.all = all;
        copies[0] = gray;
        this.read = new ArrayList<>(read);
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
        add(rings, matrix.rings(), 1);
        GrayU8 frame = copies[0];
        int side = Math.min(frame.width, frame.height);
        if (side / 2 >= LEAST_SIDE) {
            add(rings, QrDetector.findFinderPatterns(DmBinarizer.blackMatrix(copy(1)), true), 2);
        }
        // On a small frame the symbols are small as well: both thresholds move to larger copies.
        int larger = 0;
        while (larger < 2 && side / (8 >> larger) < LEAST_SIDE) {
            larger++;
        }
        for (int[] threshold : THRESHOLDS) {
            int level = threshold[0] - larger;
            add(rings, QrDetector.findFinderPatterns(belowMean(copy(level), threshold[1]), true), 1 << level);
        }
        rings.removeIf(this::used);
        return rings;
    }

    private static void add(List<Ring> rings, List<Ring> more, int factor) {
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

    /** The pixels darker than the mean of those out to {@code radius} each way. */
    private static Bits belowMean(GrayU8 gray, int radius) {
        GrayU8 mean = new GrayU8(gray.width, gray.height);
        BoxMean.mean(gray, mean, radius);
        Bits bits = new Bits(gray.width, gray.height);
        for (int y = 0; y < gray.height; y++) {
            int at = gray.startIndex + y * gray.stride;
            int from = mean.startIndex + y * mean.stride;
            int to = y * gray.width;
            for (int x = 0; x < gray.width; x++) {
                bits.data[to + x] = (gray.data[at + x] & 255) < (mean.data[from + x] & 255) - 1;
            }
        }
        return bits;
    }

    /** The frame halved {@code level} times. */
    private GrayU8 copy(int level) {
        if (copies[level] == null) {
            copies[level] = Geometry.boxDownscaled(copies[0], 1 << level).image();
        }
        return copies[level];
    }

    /** How many times the frame is halved for modules of {@code module} pixels to be read from it. */
    private static int level(double module) {
        int level = 0;
        while (level < 5 && module / (1 << level) >= MODULE) {
            level++;
        }
        return level;
    }

    /** Whether {@code ring} lies in a symbol read. */
    private boolean used(Ring ring) {
        for (List<ImagePoint> corners : read) {
            boolean in = false;
            for (int i = 0; i < corners.size(); i++) {
                ImagePoint a = corners.get(i);
                ImagePoint b = corners.get((i + 1) % corners.size());
                if (a.y() > ring.y != b.y() > ring.y && ring.x < (b.x() - a.x()) * (ring.y - a.y()) / (b.y() - a.y()) + a.x()) {
                    in = !in;
                }
            }
            if (in) {
                return true;
            }
        }
        return false;
    }

    private void sets(List<Ring> rings) {
        int tried = 0;
        for (FinderSet set : QrDetector.generateSets(new ArrayList<>(rings))) {
            if (used(set.bl()) || used(set.tl()) || used(set.tr())) {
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
        left.removeIf(this::used);
        left.sort((a, b) -> Double.compare(b.size, a.size));
        int tried = 0;
        for (int i = 0; i < left.size(); i++) {
            for (int j = i + 1; j < left.size(); j++) {
                Ring a = left.get(i);
                Ring b = left.get(j);
                double modules = P.distance(a.point(), b.point()) / ((a.size + b.size) / 14);
                if (a.size > 1.5 * b.size || modules < 13 || modules > 120 || used(a) || used(b)) {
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
        left.removeIf(this::used);
        left.sort((a, b) -> Double.compare(b.size, a.size));
        for (Ring ring : left.subList(0, Math.min(MOST_SINGLES, left.size()))) {
            if (done()) {
                return;
            }
            if (!used(ring)) {
                single(ring);
            }
        }
    }

    private void single(Ring ring) {
        int level = level(ring.size / 7);
        GrayU8 gray = copy(level);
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
            if (used(ring)) {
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
        int level = level(size / 7);
        GrayU8 gray = copy(level);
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
        int level = level(size);
        double scale = 1.0 / (1 << level);
        Found hit = read(copy(level), P.mul(set.tl().point(), scale), P.mul(set.tr().point(), scale), P.mul(set.bl().point(), scale), size * scale);
        if (hit == null) {
            return false;
        }
        List<ImagePoint> corners = new ArrayList<>(4);
        for (ImagePoint corner : hit.corners()) {
            corners.add(new ImagePoint(corner.x() / scale, corner.y() / scale));
        }
        found.add(new Found(hit.text(), hit.bytes(), List.copyOf(corners), hit.orientationDegrees(), hit.details()));
        read.add(corners);
        return true;
    }

    /** The grid of a symbol of one dimension by the middles of its three finders and of where a fourth would be, clockwise from the top left. */
    private static final class Corners {
        private final QrPattern pattern;
        private final P[] at;
        private final P[] modules;
        private double agreement;

        Corners(QrPattern pattern, P tl, P tr, P br, P bl) {
            this.pattern = pattern;
            double far = pattern.dimension - 3.5;
            at = new P[]{new P(tl.x, tl.y), new P(tr.x, tr.y), br, new P(bl.x, bl.y)};
            modules = new P[]{new P(3.5, 3.5), new P(far, 3.5), new P(far, far), new P(3.5, far)};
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
                        // The far corner has no finder to hold it.
                        double size = corner == 2 ? 2 * step : step;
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
    }

    /** The symbol whose finders are in the middle of {@code tl}, {@code tr} and {@code bl}, with modules of about {@code module} pixels. */
    private static Found read(GrayU8 gray, P tl, P tr, P bl, double module) {
        double side = (P.distance(tl, tr) + P.distance(tl, bl)) / 2 / module + 7;
        int nearest = (int) Math.round((side - 17) / 4) * 4 + 17;
        List<Corners> tries = new ArrayList<>(3);
        for (int dimension = Math.max(21, nearest - 4); dimension <= Math.min(177, nearest + 4); dimension += 4) {
            Corners corners = farCorner(gray, QrPattern.of(dimension), tl, tr, bl);
            if (corners.agreement >= ROUGH) {
                corners.climb(gray, 0.7 * module, 0.3 * module, true);
                tries.add(corners);
            }
        }
        tries.sort((a, b) -> Double.compare(b.agreement, a.agreement));
        for (Corners corners : tries.subList(0, Math.min(2, tries.size()))) {
            corners.climb(gray, 0.25 * module, 0.03 * module, false);
            if (corners.agreement >= LEAST) {
                Found hit = decode(gray, corners.pattern, corners.warp());
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    /** The corners with the far one where the patterns agree best: on a symbol seen at an angle it is off the parallelogram the finders span. */
    private static Corners farCorner(GrayU8 gray, QrPattern pattern, P tl, P tr, P bl) {
        P across = P.sub(tr, tl);
        P down = P.sub(bl, tl);
        double step = 1.0 / Math.max(4, (pattern.dimension - 7) / 3);
        Corners best = null;
        for (double i = -0.3; i <= 0.45; i += step) {
            for (double j = -0.3; j <= 0.45; j += step) {
                P br = P.add(tl, P.add(P.mul(across, 1 + i), P.mul(down, 1 + j)));
                Corners here = new Corners(pattern, tl, tr, br, bl);
                here.agreement = here.agreement(gray, true);
                if (best == null || here.agreement > best.agreement) {
                    best = here;
                }
            }
        }
        return best;
    }

    /** Decodes the modules as they are, then on the bent grid, then with the blur taken out. */
    private static Found decode(GrayU8 gray, QrPattern pattern, Warp warp) {
        double[][] modules = sample(gray, pattern.dimension, warp::apply);
        Found hit = decode(modules, warp);
        if (hit != null) {
            return hit;
        }
        QrMesh mesh = new QrMesh(gray, pattern, warp, new QrUnblur.Darkness(modules, 5));
        modules = sample(gray, pattern.dimension, mesh::apply);
        hit = decode(modules, warp);
        if (hit != null) {
            return hit;
        }
        for (int light : LIGHT) {
            double[][] dark = new QrUnblur.Darkness(modules, light).dark;
            double[][] sharp = null;
            for (int size = 1; size <= 2; size++) {
                sharp = QrUnblur.sharpened(dark, pattern.known, sharp, size);
                if (sharp == null) {
                    break;
                }
                hit = symbol(sharp, warp);
                for (int blur = size; hit == null && blur <= 2; blur++) {
                    double[][] unblurred = QrUnblur.unblurred(dark, pattern.known, sharp, blur);
                    hit = unblurred == null ? null : symbol(unblurred, warp);
                }
                if (hit != null) {
                    return hit;
                }
            }
        }
        return null;
    }

    /** Each module against those around it, near and a little farther. */
    private static Found decode(double[][] modules, Warp warp) {
        Found hit = symbol(new QrUnblur.Darkness(modules, 4).dark, warp);
        return hit != null ? hit : symbol(new QrUnblur.Darkness(modules, 7).dark, warp);
    }

    private static Found symbol(double[][] dark, Warp warp) {
        int d = dark.length - 2 * QUIET;
        Bits bits = new Bits(d, d);
        for (int y = 0; y < d; y++) {
            for (int x = 0; x < d; x++) {
                if (dark[y + QUIET][x + QUIET] > 0) {
                    bits.set(x, y);
                }
            }
        }
        return QrDetector.decode(new Grid(bits, QrDetector.corners(warp, d)));
    }

    private interface Place {
        P of(double u, double v);
    }

    /** The mean gray in the middle of every module and of the quiet zone around, as row and column. */
    private static double[][] sample(GrayU8 gray, int dimension, Place place) {
        int n = dimension + 2 * QUIET;
        double[][] out = new double[n][n];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                double sum = 0;
                for (int j = -1; j <= 1; j++) {
                    for (int i = -1; i <= 1; i++) {
                        P at = place.of(x - QUIET + 0.5 + 0.2 * i, y - QUIET + 0.5 + 0.2 * j);
                        sum += QrPattern.gray(gray, at.x, at.y);
                    }
                }
                out[y][x] = sum / 9;
            }
        }
        return out;
    }
}
