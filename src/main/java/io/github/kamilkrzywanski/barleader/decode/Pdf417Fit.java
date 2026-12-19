/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.SymbolDetails;
import io.github.kamilkrzywanski.barleader.ecc.ReedSolomonException;
import io.github.kamilkrzywanski.barleader.image.BlackMatrix;
import io.github.kamilkrzywanski.barleader.image.BoxMean;
import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * PDF417 symbols read from the gray image by their start pattern, where ink that spread, blur or bent paper leaves
 * no bar of a width {@link Pdf417ScanningDecoder} can measure. The row indicators right of the start pattern name on
 * every line the row it lies in, and together the rows, the columns and the error correction level. From there the
 * columns are followed one by one: every codeword begins with a bar after a space, so the line between two columns is
 * the sharpest edge there is, and the rows change colour at the same height on both sides of it. Each codeword is the
 * one of the 929 of its row whose bars, spread and blurred as the start pattern shows, agree best with the gray. A
 * truncated symbol, which ends after its last column with one bar, reads as a whole one does.
 *
 * <p>With findAll 86 of the 87 labelled PDF417 of BarBeR read with it and 70 without, 12 of the 16 more on excise stamps,
 * and fast mode reads 468 of 600 random synthetic symbols, many with spread ink, blurred or bent, instead of 140.
 */
public final class Pdf417Fit {
    /** Samples of a module along a row. */
    private static final int SAMPLES = 3;
    private static final int WORD = 17 * SAMPLES;
    private static final int[] START = {8, 1, 1, 1, 1, 1, 1, 3};
    /** How far from 17 modules the edges of the same kind of a start pattern lie, two and two bars. */
    private static final int[] START_EDGES = {9, 2, 2, 2, 2, 2, 4};
    /** Rows and columns of the image looked at for a start pattern. */
    private static final int STEP = 4;
    /** Places along the height of a symbol that follow its columns each for itself. */
    private static final int NODES = 5;
    private static final int MOST_TRACKS = 6;

    private Pdf417Fit() {
    }

    /** One symbol: its corners from the start pattern clockwise as it is read, and how far it is turned. */
    public record Found(String text, byte[] bytes, List<ImagePoint> corners, int degrees, SymbolDetails details) {
    }

    private record Point(double x, double y) {
        Point plus(Point other, double times) {
            return new Point(x + other.x * times, y + other.y * times);
        }

        Point minus(Point other) {
            return new Point(x - other.x, y - other.y);
        }

        double length() {
            return Math.hypot(x, y);
        }
    }

    /**
     * The symbols of {@code gray} whose start patterns show on {@code black}, its black matrix, outside the symbols already
     * {@code read}; when that shows none to read, and {@code thorough}, on a matrix that keeps the thin spaces between bars
     * whose ink spread, which takes as long as the search.
     */
    public static List<Found> read(GrayU8 gray, BlackMatrix black, List<List<ImagePoint>> read, boolean thorough) {
        List<Found> found = read(gray, tracks(black), read);
        return found.isEmpty() && thorough ? read(gray, tracks(sharper(gray, black)), read) : found;
    }

    /** How far the mean of a pixel reaches each way, and how much off it a pixel is one of an edge. */
    private static final int MEAN = 5;
    private static final int EDGE = 8;

    /** {@code black}, but beside an edge the pixels darker than the mean of those around them. */
    private static BlackMatrix sharper(GrayU8 gray, BlackMatrix black) {
        GrayU8 mean = new GrayU8(gray.width, gray.height);
        BoxMean.mean(gray, mean, MEAN);
        BlackMatrix dark = BlackMatrix.blank(gray.width, gray.height);
        boolean[] row = new boolean[gray.width];
        for (int y = 0; y < gray.height; y++) {
            black.copyRow(y, row, 0);
            for (int x = 0; x < gray.width; x++) {
                int off = gray.get(x, y) - mean.get(x, y);
                if (off < -EDGE || off > EDGE) {
                    row[x] = off < 0;
                }
            }
            dark.setRow(y, row);
        }
        return dark;
    }

    private static List<Found> read(GrayU8 gray, List<Track> tracks, List<List<ImagePoint>> read) {
        List<Found> found = new ArrayList<>();
        int tried = 0;
        for (Track track : tracks) {
            if (covered(track, read) || covered(track, found.stream().map(Found::corners).collect(Collectors.toList()))) {
                continue;
            }
            if (++tried > MOST_TRACKS) {
                break;
            }
            Found hit = new Symbol(gray, track).read();
            if (hit != null) {
                found.add(hit);
            }
        }
        return found;
    }

    private static boolean covered(Track track, List<List<ImagePoint>> read) {
        Point at = track.middle();
        for (List<ImagePoint> corners : read) {
            boolean in = false;
            double near = Double.MAX_VALUE;
            for (int i = 0; i < corners.size(); i++) {
                ImagePoint a = corners.get(i);
                ImagePoint b = corners.get((i + 1) % corners.size());
                if (a.y() > at.y != b.y() > at.y && at.x < (b.x() - a.x()) * (at.y - a.y()) / (b.y() - a.y()) + a.x()) {
                    in = !in;
                }
                near = Math.min(near, distance(at, a, b));
            }
            if (in || near < 17 * track.module) {
                return true;
            }
        }
        return false;
    }

    private static double distance(Point p, ImagePoint a, ImagePoint b) {
        double dx = b.x() - a.x();
        double dy = b.y() - a.y();
        double along = Math.max(0, Math.min(1, ((p.x - a.x()) * dx + (p.y - a.y()) * dy) / Math.max(1e-9, dx * dx + dy * dy)));
        return Math.hypot(p.x - a.x() - along * dx, p.y - a.y() - along * dy);
    }

    /** A start pattern crossed by lines of the image one after another: where each enters it and leaves it. */
    private static final class Track {
        private final List<Point> outer = new ArrayList<>();
        private final List<Point> inner = new ArrayList<>();
        private int last;
        private double module;

        Point middle() {
            Point a = outer.get(outer.size() / 2);
            return a.plus(inner.get(inner.size() / 2).minus(a), 0.5);
        }

        double length() {
            return outer.get(outer.size() - 1).minus(outer.get(0)).length();
        }
    }

    /** The start patterns of {@code black}, read along its rows and its columns and both ways, the longest first. */
    private static List<Track> tracks(BlackMatrix black) {
        List<Track> done = new ArrayList<>();
        boolean[] row = new boolean[black.width()];
        for (boolean columns : new boolean[]{false, true}) {
            int lines = columns ? black.width() : black.height();
            int length = columns ? black.height() : black.width();
            boolean[][] across = columns ? columns(black) : null;
            int[] edges = new int[length + 2];
            List<Track> open = new ArrayList<>();
            for (int at = STEP / 2; at < lines; at += STEP) {
                if (!columns) {
                    black.copyRow(at, row, 0);
                }
                int count = edges(columns ? across[at / STEP] : row, edges);
                for (int way = 0; way < 2; way++) {
                    // edges[i] to edges[i + 1] is a bar for even i; read backwards the last bar comes first.
                    for (int i = way == 0 ? 0 : 1; i + 8 < count; i += 2) {
                        match(open, edges, way == 0 ? i : i + 8, way == 0 ? 1 : -1, at, columns);
                    }
                }
                int now = at;
                open.removeIf(track -> {
                    if (now - track.last <= 4 * STEP) {
                        return false;
                    }
                    keep(done, track);
                    return true;
                });
            }
            open.forEach(track -> keep(done, track));
        }
        done.sort((a, b) -> Double.compare(b.length(), a.length()));
        return done;
    }

    private static void keep(List<Track> done, Track track) {
        if (track.outer.size() >= 4 && track.length() >= 6 * track.module) {
            done.add(track);
        }
    }

    /** The columns {@link #tracks} looks at, taken row by row, as the rows lie in memory. */
    private static boolean[][] columns(BlackMatrix black) {
        boolean[][] out = new boolean[(black.width() + STEP - 1) / STEP][black.height()];
        for (int y = 0; y < black.height(); y++) {
            for (int at = STEP / 2, i = 0; at < black.width(); at += STEP, i++) {
                out[i][y] = black.get(at, y);
            }
        }
        return out;
    }

    /** The places where the colour changes along a line, from the first bar on: its begin, its end, and so on. */
    private static int edges(boolean[] line, int[] edges) {
        int count = 0;
        boolean dark = false;
        for (int i = 0; i < line.length; i++) {
            if (line[i] != dark) {
                edges[count++] = i;
                dark = line[i];
            }
        }
        if (dark) {
            edges[count++] = line.length;
        }
        return count;
    }

    /** Adds the start pattern whose nine edges begin at {@code from}, when they are one, to the track it continues or a new one. */
    private static void match(List<Track> open, int[] edges, int from, int way, int at, boolean columns) {
        double total = way * (edges[from + 8 * way] - edges[from]);
        double module = total / 17;
        if (module < 0.9) {
            return;
        }
        double slack = 0.55 * module + 0.6;
        double bar = way * (edges[from + way] - edges[from]);
        if (bar < 6.4 * module - 0.6 || bar > 9 * module) {
            return;
        }
        for (int i = 0; i < 7; i++) {
            double apart = way * (edges[from + (i + 2) * way] - edges[from + i * way]);
            if (Math.abs(apart - START_EDGES[i] * module) > slack) {
                return;
            }
        }
        double a = edges[from];
        double b = edges[from + 8 * way];
        Point outer = columns ? new Point(at + 0.5, a) : new Point(a, at + 0.5);
        Point inner = columns ? new Point(at + 0.5, b) : new Point(b, at + 0.5);
        Track best = null;
        for (Track track : open) {
            Point last = track.outer.get(track.outer.size() - 1);
            double off = columns ? outer.y - last.y : outer.x - last.x;
            Point lastInner = track.inner.get(track.inner.size() - 1);
            boolean sameWay = (columns ? lastInner.y - last.y : lastInner.x - last.x) * way > 0;
            if (sameWay && at > track.last && Math.abs(off) < 1.2 * (at - track.last) + module
                    && module < 1.3 * track.module && track.module < 1.3 * module) {
                best = track;
                break;
            }
        }
        if (best == null) {
            best = new Track();
            best.module = module;
            open.add(best);
        }
        best.outer.add(outer);
        best.inner.add(inner);
        best.last = at;
        best.module += (module - best.module) / best.outer.size();
    }

    /** The symbol right of one start pattern. */
    private static final class Symbol {
        private final GrayU8 gray;
        private final Track track;
        /** One module along the rows and one along the start pattern, in pixels. */
        private Point right;
        private Point down;
        private double module;
        /** The edges between the columns, {@link #NODES} points down each: that of the start pattern first. */
        private final List<Point[]> edges = new ArrayList<>();
        /** The height of the edges in modules, and lines a module. */
        private double height;
        private double spread;
        private double blur;

        Symbol(GrayU8 gray, Track track) {
            this.gray = gray;
            this.track = track;
        }

        Found read() {
            if (!place() || inkOfStart() < LEAST_START) {
                return null;
            }
            Rows rows = indicators();
            if (rows == null) {
                return null;
            }
            int[][] words = new int[rows.count][rows.columns];
            double[][] margins = new double[rows.count][rows.columns];
            double[][] templates = templates();
            for (int column = 0; column < rows.columns; column++) {
                // The start pattern and the indicators come first.
                Read[] reads = column(column + 2, rows, templates);
                if (reads == null) {
                    return null;
                }
                for (int row = 0; row < rows.count; row++) {
                    words[row][column] = reads[row].word;
                    margins[row][column] = reads[row].margin;
                }
            }
            Decoded decoded = decode(words, margins, rows.level);
            if (decoded == null || decoded.text().isBlank()) {
                return null;
            }
            Point[] near = edges.get(0);
            Point[] far = farEdge(rows, templates);
            List<ImagePoint> corners = new ArrayList<>(4);
            for (Point p : List.of(at(near, rows.top()), at(far, rows.top()), at(far, rows.bottom()), at(near, rows.bottom()))) {
                corners.add(new ImagePoint(p.x, p.y));
            }
            int degrees = Math.floorMod((int) Math.round(Math.toDegrees(Math.atan2(right.y, right.x))), 360);
            return new Found(decoded.text(), decoded.bytes(), List.copyOf(corners), degrees, decoded.details());
        }

        /** The right edge of the symbol: that of its stop pattern, past the right row indicators, or of the bar that ends a truncated one. */
        private Point[] farEdge(Rows rows, double[][] templates) {
            int column = rows.columns + 2;
            Point[] before = edges.get(column - 1);
            Point[] last = edges.get(column);
            int right = 0;
            Read[] reads = column(column, rows, templates);
            for (int row = 0; reads != null && row < rows.count; row++) {
                right += reads[row].word / 30 == row / 3 ? 1 : 0;
            }
            boolean whole = right * 2 > rows.count;
            Point[] from = whole ? edges.get(column + 1) : last;
            Point[] back = whole ? last : before;
            Point[] out = new Point[NODES];
            for (int i = 0; i < NODES; i++) {
                out[i] = from[i].plus(from[i].minus(back[i]), (whole ? 18 : 1) / 17.0);
            }
            return out;
        }

        /** The edges of the start pattern, a little past both its ends, from the points of the track. */
        private boolean place() {
            double[] outer = line(track.outer);
            double[] inner = line(track.inner);
            // As x and y of a point and of the direction down the pattern.
            Point along = new Point(outer[2] + inner[2], outer[3] + inner[3]);
            along = new Point(along.x / along.length(), along.y / along.length());
            Point across = new Point(inner[0] - outer[0], inner[1] - outer[1]);
            double off = across.x * along.x + across.y * along.y;
            right = across.plus(along, -off);
            module = right.length() / 17;
            if (module < 0.8) {
                return false;
            }
            right = new Point(right.x / 17, right.y / 17);
            // Read from the start pattern on, the rows go down clockwise of their direction.
            down = new Point(-right.y, right.x);
            Point first = new Point(outer[0], outer[1]);
            double from = Double.MAX_VALUE;
            double to = -Double.MAX_VALUE;
            for (Point p : track.outer) {
                double at = ((p.x - first.x) * down.x + (p.y - first.y) * down.y) / (module * module);
                from = Math.min(from, at);
                to = Math.max(to, at);
            }
            double past = Math.max(2, 0.12 * (to - from));
            from -= past;
            to += past;
            height = to - from;
            if (height < 5 || height > 600) {
                return false;
            }
            Point[] start = new Point[NODES];
            Point[] end = new Point[NODES];
            for (int i = 0; i < NODES; i++) {
                Point p = first.plus(down, from + (to - from) * i / (NODES - 1));
                start[i] = p;
                end[i] = p.plus(right, 17);
            }
            edges.add(start);
            edges.add(end);
            return true;
        }

        /** The line nearest to {@code points} without those farthest from it: x and y of a point on it and of its direction. */
        private static double[] line(List<Point> points) {
            List<Point> left = new ArrayList<>(points);
            double[] line = null;
            for (int pass = 0; pass < 3; pass++) {
                double mx = 0;
                double my = 0;
                for (Point p : left) {
                    mx += p.x / left.size();
                    my += p.y / left.size();
                }
                double xx = 0;
                double yy = 0;
                double xy = 0;
                for (Point p : left) {
                    xx += (p.x - mx) * (p.x - mx);
                    yy += (p.y - my) * (p.y - my);
                    xy += (p.x - mx) * (p.y - my);
                }
                double angle = 0.5 * Math.atan2(2 * xy, xx - yy);
                double dx = Math.cos(angle);
                double dy = Math.sin(angle);
                Point first = points.get(0);
                Point last = points.get(points.size() - 1);
                if (dx * (last.x - first.x) + dy * (last.y - first.y) < 0) {
                    dx = -dx;
                    dy = -dy;
                }
                line = new double[]{mx, my, dx, dy};
                double[] off = new double[left.size()];
                for (int i = 0; i < off.length; i++) {
                    off[i] = Math.abs((left.get(i).x - mx) * dy - (left.get(i).y - my) * dx);
                }
                double[] sorted = off.clone();
                Arrays.sort(sorted);
                double most = Math.max(1, 3 * sorted[sorted.length / 2]);
                List<Point> near = new ArrayList<>();
                for (int i = 0; i < off.length; i++) {
                    if (off[i] <= most) {
                        near.add(left.get(i));
                    }
                }
                if (near.size() < 4) {
                    break;
                }
                left = near;
            }
            return line;
        }

        /** The point {@code down} modules down {@code edge}. */
        private Point at(Point[] edge, double down) {
            double at = Math.max(0, Math.min(1, down / height)) * (NODES - 1);
            int i = Math.min(NODES - 2, (int) at);
            return edge[i].plus(edge[i + 1].minus(edge[i]), at - i);
        }

        /** The darkness, 0 to 255, along column {@code column} {@code down} modules down, {@link #SAMPLES} a module, as many more past both ends as {@code more}. */
        private double[] profile(int column, double down, int more) {
            Point from = at(edges.get(column), down);
            Point step = at(edges.get(column + 1), down).minus(from);
            double[] out = new double[WORD + 2 * more];
            double pixels = step.length() / WORD;
            int parts = Math.max(1, Math.min(4, (int) Math.round(pixels)));
            for (int i = 0; i < out.length; i++) {
                double sum = 0;
                for (int part = 0; part < parts; part++) {
                    Point p = from.plus(step, (i - more + (part + 0.5) / parts) / WORD);
                    sum += 255 - gray(p.x, p.y);
                }
                out[i] = sum / parts;
            }
            return out;
        }

        private double gray(double x, double y) {
            double px = Math.max(0, Math.min(gray.width - 1.001, x - 0.5));
            double py = Math.max(0, Math.min(gray.height - 1.001, y - 0.5));
            int x0 = (int) px;
            int y0 = (int) py;
            double fx = px - x0;
            double fy = py - y0;
            int at = gray.startIndex + y0 * gray.stride + x0;
            double above = (gray.data[at] & 255) * (1 - fx) + (gray.data[at + 1] & 255) * fx;
            at += gray.stride;
            double below = (gray.data[at] & 255) * (1 - fx) + (gray.data[at + 1] & 255) * fx;
            return above * (1 - fy) + below * fy;
        }

        /** How well the gray has to show a start pattern, 1 at best: those of symbols read do so by 0.87 or more, nine in ten others by less than 0.7. */
        private static final double LEAST_START = 0.7;

        /** Takes how far the ink spread on each side of a bar and how wide the blur is, in modules, from the start pattern, and tells how well it shows with them. */
        private double inkOfStart() {
            List<double[]> lines = new ArrayList<>();
            for (double at = 0.15 * height; at < 0.86 * height; at += Math.max(0.5, height / 24)) {
                lines.add(profile(0, at, 0));
            }
            double best = -Double.MAX_VALUE;
            for (double s = -0.2; s < 0.46; s += 0.05) {
                for (double b = 0.15; b < 0.9; b += 0.1) {
                    double[] template = template(START, s, b);
                    double sum = 0;
                    for (double[] line : lines) {
                        sum += agreement(line, 0, template);
                    }
                    if (sum > best) {
                        best = sum;
                        spread = s;
                        blur = b;
                    }
                }
            }
            return best / lines.size();
        }

        /** What the left row indicators tell: where the rows lie, in modules down, and how many rows and columns there are. */
        private record Rows(int count, int columns, int level, double first, double pitch) {
            double top() {
                return first;
            }

            double bottom() {
                return first + count * pitch;
            }
        }

        /** How far down the rows may lead a module to the right, where a symbol seen at an angle has them not square to its start pattern. */
        private static final double[] SLOPES = {0, 0.06, -0.06, 0.12, -0.12, 0.18, -0.18};

        private Rows indicators() {
            refineEdge(1);
            Point[] start = edges.get(0);
            Point[] end = edges.get(1);
            edges.add(new Point[NODES]);
            double[] share = new double[1];
            double[][] templates = templates();
            Point[] next = null;
            double most = 0;
            for (double slope : SLOPES) {
                Point[] tried = new Point[NODES];
                for (int i = 0; i < NODES; i++) {
                    tried[i] = end[i].plus(end[i].minus(start[i]), 1).plus(down, 17 * slope);
                }
                edges.set(2, tried);
                refineEdge(2);
                if (rows((int) Math.max(24, Math.min(60, height)), templates, share) != null && share[0] > most) {
                    most = share[0];
                    next = tried;
                }
                if (most > 0.75) {
                    break;
                }
            }
            if (next == null) {
                return null;
            }
            edges.set(2, next);
            int lines = (int) Math.min(240, Math.max(40, height * Math.min(3, module)));
            double ink = spread;
            double best = ink;
            Rows found = null;
            most = LEAST_SHARE;
            for (double more : new double[]{0, 0.1, 0.2, -0.1}) {
                spread = ink + more;
                Rows rows = rows(lines, more == 0 ? templates : templates(), share);
                if (rows != null && share[0] > most) {
                    most = share[0];
                    found = rows;
                    best = spread;
                }
                if (most > 0.75) {
                    break;
                }
            }
            spread = best;
            return found;
        }

        /** The rows {@code lines} lines through the left indicators tell, and the share of them that agree. */
        private Rows rows(int lines, double[][] templates, double[] share) {
            int[] row = new int[lines];
            int[] told = new int[lines];
            double[] weight = new double[lines];
            for (int i = 0; i < lines; i++) {
                Read read = word(List.of(profile(1, (i + 0.5) * height / lines, 0)), -1, templates);
                row[i] = read.word / 30 * 3 + read.cluster;
                told[i] = read.word % 30;
                weight[i] = Math.min(0.1, read.margin);
            }
            share[0] = 0;
            return rows(row, told, weight, share);
        }

        /** The share of the lines, by how sure each is, that have to tell the same rows. */
        private static final double LEAST_SHARE = 0.35;

        /** The rows most lines agree on, their share in {@code share}; null when too few do. */
        private Rows rows(int[] row, int[] told, double[] weight, double[] share) {
            int lines = row.length;
            double all = 1e-9;
            for (double w : weight) {
                all += w;
            }
            double best = 0;
            double bestFirst = 0;
            double bestPitch = 0;
            // Two lines give a place and a pitch of the rows; the others vote.
            for (int i = 0; i < lines; i += Math.max(1, lines / 60)) {
                for (int j = i + lines / 5; j < lines; j += Math.max(1, lines / 40)) {
                    if (row[j] <= row[i] + 1) {
                        continue;
                    }
                    double pitch = (j - i) / (double) (row[j] - row[i]);
                    double modules = pitch * height / lines;
                    if (modules < 0.8 || modules > 12) {
                        continue;
                    }
                    double first = i + 0.5 - (row[i] + 0.5) * pitch;
                    double votes = 0;
                    for (int k = 0; k < lines; k++) {
                        double off = (k + 0.5 - first) / pitch - row[k] - 0.5;
                        votes += Math.abs(off) < 0.6 ? weight[k] * (1 - 0.5 * Math.abs(off)) : 0;
                    }
                    if (votes > best) {
                        best = votes;
                        bestFirst = first;
                        bestPitch = pitch;
                    }
                }
            }
            if (best < LEAST_SHARE / 2 * all) {
                return null;
            }
            // The line through the votes, and what they tell.
            double s = 0;
            double sx = 0;
            double sy = 0;
            double sxx = 0;
            double sxy = 0;
            double in = 0;
            double[][] votes = new double[3][30];
            for (int k = 0; k < lines; k++) {
                if (Math.abs((k + 0.5 - bestFirst) / bestPitch - row[k] - 0.5) < 0.75) {
                    double x = row[k] + 0.5;
                    s += weight[k];
                    sx += weight[k] * x;
                    sy += weight[k] * (k + 0.5);
                    sxx += weight[k] * x * x;
                    sxy += weight[k] * x * (k + 0.5);
                    votes[row[k] % 3][told[k]] += weight[k];
                    in += weight[k];
                }
            }
            double wide = s * sxx - sx * sx;
            if (wide > 1e-9) {
                bestPitch = (s * sxy - sx * sy) / wide;
                bestFirst = (sy - bestPitch * sx) / s;
            }
            int third = most(votes[0]);
            int levelAndRows = most(votes[1]);
            int columns = most(votes[2]) + 1;
            if (third < 0 || levelAndRows < 0 || columns < 1) {
                return null;
            }
            int count = 3 * third + levelAndRows % 3 + 1;
            int level = levelAndRows / 3;
            if (count < 3 || count > 90 || level > 8 || count * columns > 928 || count * columns - (2 << level) < 1) {
                return null;
            }
            double first = bestFirst * height / lines;
            double pitch = bestPitch * height / lines;
            if (pitch < 0.8 || first < -4 * pitch || first + count * pitch > height + 4 * pitch) {
                return null;
            }
            share[0] = in / all;
            return new Rows(count, columns, level, first, pitch);
        }

        private static int most(double[] votes) {
            int best = -1;
            for (int i = 0; i < votes.length; i++) {
                if (votes[i] > 0 && (best < 0 || votes[i] > votes[best])) {
                    best = i;
                }
            }
            return best;
        }

        /** The mean margin of a column below which its rows may be one off. */
        private static final double UNSURE = 0.06;

        /** The codewords of {@code column}, whose left edge is known, each row; null when it leaves the image. */
        private Read[] column(int column, Rows rows, double[][] templates) {
            Read[] best = null;
            double most = -1;
            Point[] edge = null;
            for (int off : new int[]{0, 1, -1}) {
                while (edges.size() > column + 1) {
                    edges.remove(edges.size() - 1);
                }
                if (!follow(column, rows, off * rows.pitch)) {
                    continue;
                }
                Read[] reads = new Read[rows.count];
                double sum = 0;
                for (int row = 0; row < rows.count; row++) {
                    reads[row] = word(column, rows, row, templates);
                    sum += reads[row].margin;
                }
                if (sum > most) {
                    most = sum;
                    best = reads;
                    edge = edges.get(column + 1);
                }
                if (off == 0 && sum > UNSURE * rows.count) {
                    break;
                }
            }
            if (best != null) {
                if (edges.size() > column + 1) {
                    edges.set(column + 1, edge);
                } else {
                    edges.add(edge);
                }
            }
            return best;
        }

        /** Places the edge right of {@code column}, whose left one is known, going on as the edges before but {@code lower} modules down. */
        private boolean follow(int column, Rows rows, double lower) {
            Point[] before = edges.get(column - 1);
            Point[] last = edges.get(column);
            Point[] next = new Point[NODES];
            for (int i = 0; i < NODES; i++) {
                next[i] = last[i].plus(last[i].minus(before[i]), 1).plus(down, lower);
            }
            edges.add(next);
            refineEdge(column + 1);
            refineRows(column, rows);
            refineEdge(column + 1);
            Point middle = next[NODES / 2];
            return middle.x > 0 && middle.y > 0 && middle.x < gray.width && middle.y < gray.height;
        }

        /** Moves the nodes of edge {@code index} along the rows to where light turns dark on all of them. */
        private void refineEdge(int index) {
            Point[] edge = edges.get(index);
            Point[] before = edges.get(index - 1);
            double[] shift = new double[NODES];
            double[] sure = new double[NODES];
            int reach = (int) (1.4 * SAMPLES * 2);
            int lines = 6;
            for (int node = 0; node < NODES; node++) {
                double[] mean = new double[4 * reach + 1];
                for (int k = 0; k < lines; k++) {
                    double at = (node + (k + 0.5) / lines * 1.4 - 0.7) / (NODES - 1) * height;
                    if (at < 0.06 * height || at > 0.94 * height) {
                        continue;
                    }
                    Point p = at(edge, at);
                    Point step = p.minus(at(before, at));
                    for (int i = 0; i < mean.length; i++) {
                        Point q = p.plus(step, (i - 2 * reach) / (2.0 * WORD));
                        mean[i] += 255 - gray(q.x, q.y);
                    }
                }
                double best = -Double.MAX_VALUE;
                for (int d = -reach; d <= reach; d++) {
                    int c = 2 * reach + d;
                    int half = SAMPLES;
                    double value = mean[c + half] + 0.5 * mean[c + half / 2] - mean[c - half] - 0.5 * mean[c - half / 2];
                    value -= 0.15 * Math.abs(value) * d * d / (double) (reach * reach);
                    if (value > best) {
                        best = value;
                        shift[node] = d / (2.0 * WORD);
                    }
                }
                sure[node] = Math.max(1, best);
            }
            // A straight line through the shifts, and half of what a node is off it.
            double s = 0;
            double sx = 0;
            double sy = 0;
            double sxx = 0;
            double sxy = 0;
            for (int i = 0; i < NODES; i++) {
                s += sure[i];
                sx += sure[i] * i;
                sy += sure[i] * shift[i];
                sxx += sure[i] * i * i;
                sxy += sure[i] * i * shift[i];
            }
            double slope = (s * sxy - sx * sy) / (s * sxx - sx * sx);
            double base = (sy - slope * sx) / s;
            for (int i = 0; i < NODES; i++) {
                double to = 0.5 * (base + slope * i) + 0.5 * shift[i];
                edge[i] = edge[i].plus(edge[i].minus(before[i]), to);
            }
        }

        /** Moves the right edge of {@code column} up or down to where its rows meet between the lines of {@link Rows}. */
        private void refineRows(int column, Rows rows) {
            Point[] edge = edges.get(column + 1);
            Point[] was = edge.clone();
            double best = -Double.MAX_VALUE;
            Point[] found = was;
            for (int top = -4; top <= 4; top++) {
                for (int bottom = -4; bottom <= 4; bottom++) {
                    for (int i = 0; i < NODES; i++) {
                        double move = (top + (bottom - top) * i / (NODES - 1.0)) * 0.125 * rows.pitch;
                        edge[i] = was[i].plus(down, move);
                    }
                    double value = meeting(column, rows) * (1 - 0.004 * (top * top + bottom * bottom));
                    if (value > best) {
                        best = value;
                        found = edge.clone();
                    }
                }
            }
            System.arraycopy(found, 0, edge, 0, NODES);
        }

        /** How much the gray changes from row to row in the right half of {@code column}, less what it changes within them. */
        private double meeting(int column, Rows rows) {
            Point[] left = edges.get(column);
            Point[] right = edges.get(column + 1);
            double sum = 0;
            int step = Math.max(1, rows.count / 16);
            for (int row = 1; row < rows.count; row += step) {
                double edge = rows.first + row * rows.pitch;
                for (int i = 0; i < 12; i++) {
                    double u = 0.35 + 0.62 * (i + 0.5) / 12;
                    double above = gray(left, right, edge - 0.3 * rows.pitch, u);
                    double below = gray(left, right, edge + 0.3 * rows.pitch, u);
                    double aboveThat = gray(left, right, edge - 0.7 * rows.pitch, u);
                    sum += Math.abs(above - below) - Math.abs(above - aboveThat);
                }
            }
            return sum;
        }

        private double gray(Point[] left, Point[] right, double down, double across) {
            Point a = at(left, down);
            Point p = a.plus(at(right, down).minus(a), across);
            return gray(p.x, p.y);
        }

        private record Read(int word, int cluster, double margin) {
        }

        private Read word(int column, Rows rows, int row, double[][] templates) {
            List<double[]> lines = new ArrayList<>(5);
            for (double at : new double[]{0.28, 0.4, 0.5, 0.6, 0.72}) {
                lines.add(profile(column, rows.first + (row + at) * rows.pitch, 0));
            }
            return word(lines, row % 3, templates);
        }

        /** The codeword whose template agrees best with the sum of {@code lines}, of {@code cluster} 0 to 2 or of any for -1. */
        private static Read word(List<double[]> lines, int cluster, double[][] templates) {
            double[] sum = new double[WORD];
            for (double[] line : lines) {
                for (int i = 0; i < WORD; i++) {
                    sum[i] += line[i] / lines.size();
                }
            }
            unit(sum);
            double best = -2;
            double second = -2;
            int at = 0;
            for (int i = 0; i < Pdf417Symbols.COUNT; i++) {
                if (cluster >= 0 && CLUSTERS[i] != cluster) {
                    continue;
                }
                double value = 0;
                double[] template = templates[i];
                for (int k = 0; k < WORD; k++) {
                    value += sum[k] * template[k];
                }
                if (value > best) {
                    second = best;
                    best = value;
                    at = i;
                } else if (value > second) {
                    second = value;
                }
            }
            return new Read(Pdf417Symbols.codewordAt(at), CLUSTERS[at], best - second);
        }

        private double[][] templates() {
            double[][] out = new double[Pdf417Symbols.COUNT][];
            for (int i = 0; i < out.length; i++) {
                out[i] = template(BARS[i], spread, blur);
            }
            return out;
        }

        private static Decoded decode(int[][] words, double[][] margins, int level) {
            int columns = words[0].length;
            int[] codewords = new int[words.length * columns];
            Integer[] order = new Integer[codewords.length];
            for (int i = 0; i < codewords.length; i++) {
                codewords[i] = words[i / columns][i % columns];
                order[i] = i;
            }
            Arrays.sort(order, (a, b) -> Double.compare(margins[a / columns][a % columns], margins[b / columns][b % columns]));
            int correction = 2 << level;
            for (int quarters = 0; quarters <= 2; quarters++) {
                int[] erasures = new int[correction * quarters / 4];
                for (int i = 0; i < erasures.length; i++) {
                    erasures[i] = order[i];
                }
                if (erasures.length > codewords.length || quarters > 0 && erasures.length == 0) {
                    break;
                }
                try {
                    Decoded decoded = Pdf417Decoder.decodeCodewordsContent(codewords.clone(), correction, erasures);
                    if (decoded != null) {
                        return decoded;
                    }
                } catch (ReedSolomonException failed) {
                    // With more of the least sure codewords erased it may hold.
                }
            }
            return null;
        }
    }

    /** The bars and spaces of each symbol of the table in modules, and its cluster, 0 to 2. */
    private static final int[][] BARS = new int[Pdf417Symbols.COUNT][8];
    private static final int[] CLUSTERS = new int[Pdf417Symbols.COUNT];

    static {
        for (int i = 0; i < BARS.length; i++) {
            int symbol = Pdf417Symbols.symbolAt(i) | 0x10000;
            boolean dark = true;
            int bar = 0;
            for (int bit = 16; bit >= 0; bit--) {
                if ((symbol >> bit & 1) == 1 != dark) {
                    dark = !dark;
                    bar++;
                }
                BARS[i][bar]++;
            }
            CLUSTERS[i] = Pdf417Symbols.bucket(symbol) / 3;
        }
    }

    /** The darkness of {@code bars}, a space before and a bar after them, with the ink {@code spread} and {@code blur} modules wide, mean 0 and square sum 1. */
    private static double[] template(int[] bars, double spread, double blur) {
        double[] out = new double[WORD];
        double at = 0;
        for (int i = 0; i <= bars.length; i += 2) {
            double from = at - spread;
            double to = i == bars.length ? at + 3 : at + bars[i] + spread;
            for (int k = 0; k < WORD; k++) {
                double x = (k + 0.5) / SAMPLES;
                out[k] += step((x - from) / blur) - step((x - to) / blur);
            }
            if (i < bars.length) {
                at += bars[i] + bars[i + 1];
            }
        }
        unit(out);
        return out;
    }

    /** About the share of a normal blur that lies before {@code x}. */
    private static double step(double x) {
        if (x < -3.2) {
            return 0;
        }
        if (x > 3.2) {
            return 1;
        }
        return 1 / (1 + Math.exp(-1.7 * x));
    }

    private static void unit(double[] values) {
        double mean = 0;
        for (double value : values) {
            mean += value / values.length;
        }
        double square = 1e-9;
        for (int i = 0; i < values.length; i++) {
            values[i] -= mean;
            square += values[i] * values[i];
        }
        double by = 1 / Math.sqrt(square);
        for (int i = 0; i < values.length; i++) {
            values[i] *= by;
        }
    }

    private static double agreement(double[] line, int from, double[] template) {
        double[] values = Arrays.copyOfRange(line, from, from + template.length);
        unit(values);
        double sum = 0;
        for (int i = 0; i < template.length; i++) {
            sum += values[i] * template[i];
        }
        return sum;
    }
}
