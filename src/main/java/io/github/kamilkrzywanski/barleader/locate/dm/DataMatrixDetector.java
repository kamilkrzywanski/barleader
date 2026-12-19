/*
 * Copyright 2016 Nu-book Inc.
 * Copyright 2016 ZXing authors
 * Copyright 2017 Axel Waggershauser
 * Copyright 2020 Axel Waggershauser
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.SymbolDetails;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.decode.Decoded;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Bits;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Line;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.P;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Versions;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Warp;

import java.util.ArrayList;
import java.util.List;

/**
 * Data Matrix localization ported from zxing-cpp 3.1.1 {@code DMDetector.cpp}
 * ({@code DetectPure}, the edge-tracing {@code DetectNew} path, and the
 * white-rectangle {@code DetectOld} fallback).
 *
 * <p>The image is binarized with the zxing-cpp local-average matrix binarizer.
 * The sampled module matrix is decoded by {@link DmDecoder}. There is no ZXing fallback on this path.
 * {@code DetectOld} runs only when the edge tracer yields no grid.
 * A traced symbol is sampled region by region between the alignment patterns that
 * {@link LocalGrid} finds, so a symbol that does not lie flat still samples. When at
 * least one side is 42 modules or smaller, the symbol also gets the timing-pattern
 * lookup table.
 */
public final class DataMatrixDetector {
    private static final int MIN_SYMBOL_PIXELS = 16;
    private static final int MAX_GRIDS = 8;
    private static final int MAX_EDGE_FOLLOWS = 2500;

    private DataMatrixDetector() {
    }

    /** One decoded symbol. Corners are TL, TR, BR, BL in the gray image. */
    public record Found(String text, byte[] bytes, List<ImagePoint> corners, int orientationDegrees, SymbolDetails details) {
    }

    /**
     * Binarize {@code gray} and run the detector.
     * An empty list means no Data Matrix decoded from this image.
     */
    public static List<Found> read(GrayU8 gray) {
        return read(binarize(gray));
    }

    /** Edge trace on an existing matrix. {@code Scan} calls {@link #read(GrayU8)} once. */
    static List<Found> read(Bits bits) {
        return read(bits, null);
    }

    /**
     * {@link #read(Bits)} with the four directions of the edge trace handed to {@code runAll}, which
     * runs them side by side, or one after another when it is null. The same grids come out.
     */
    static List<Found> read(Bits bits, java.util.function.Consumer<List<Runnable>> runAll) {
        List<Grid> grids = new ArrayList<>();
        Grid pure = detectPureAnyTurn(bits);
        if (pure != null) {
            Found pureHit = decode(pure);
            if (pureHit != null) {
                return List.of(pureHit);
            }
        }
        // zxing-cpp stops when DetectPure returns a grid, even if that grid does not decode.
        // A non-decoding pure candidate falls through here so the edge tracer can still run.
        if (runAll == null) {
            detectNew(bits, true, true, grids);
        } else {
            detectNewSideBySide(bits, grids, runAll);
        }
        // zxing-cpp runs the white-rectangle detector only when the edge tracer yielded nothing.
        if (grids.isEmpty()) {
            Grid legacy = DmLegacy.detect(bits);
            if (legacy != null) {
                grids.add(legacy);
            }
        }
        List<Found> found = new ArrayList<>();
        for (Grid grid : grids) {
            Found hit = decode(grid);
            if (hit != null) {
                found.add(hit);
            }
        }
        return found;
    }

    private static Bits binarize(GrayU8 gray) {
        return DmBinarizer.blackMatrix(gray);
    }

    private static Found decode(Grid grid) {
        Decoded decoded = DmDecoder.decodeContent(grid.bits);
        if (decoded == null) {
            return null;
        }
        List<ImagePoint> corners = new ArrayList<>(4);
        for (P corner : grid.corners) {
            if (!Double.isFinite(corner.x) || !Double.isFinite(corner.y)) {
                return null;
            }
            corners.add(new ImagePoint(corner.x, corner.y));
        }
        return new Found(decoded.text(), decoded.bytes(), List.copyOf(corners), orientation(grid.corners[0], grid.corners[1]), decoded.details());
    }

    private static int orientation(P a, P b) {
        int degrees = (int) Math.round(Math.toDegrees(Math.atan2(b.y - a.y, b.x - a.x)));
        return Math.floorMod(degrees, 360);
    }

    record Grid(Bits bits, P[] corners) {
    }

    private static Grid detectPure(Bits image) {
        int[] box = boundingBox(image, 8);
        return box == null ? null : detectPure(image, box);
    }

    /**
     * {@link #detectPure} for a pure symbol in any of its four turns. zxing-cpp looks for the solid L
     * along the left and the bottom of the bounding box only and leaves a symbol turned another way to
     * the edge tracer, which traces most of them but not all: of its samples it misses EDIFACT and X12
     * turned by 90 or 180 degrees, one without a quiet zone and one with modules of a pixel in every
     * turn but upright. Where two other neighbouring sides of the box are solid, the box is turned so
     * that they lie left and below, and the corners are turned back.
     */
    private static Grid detectPureAnyTurn(Bits image) {
        int[] box = boundingBox(image, 8);
        if (box == null) {
            return null;
        }
        Grid upright = detectPure(image, box);
        if (upright != null) {
            return upright;
        }
        int left = box[0];
        int top = box[1];
        int width = box[2];
        int height = box[3];
        Cursor cur = new Cursor(image, left, top, 0, 1);
        int[] edges = new int[4];
        for (int side = 0; side < 4; side++) {
            if (side > 0) {
                cur.turnLeft();
            }
            edges[side] = cur.countEdges((side % 2 == 0 ? height : width) - 1);
        }
        // Sides in the order the cursor walks them: left, bottom, right, top. Turning the box
        // clockwise `turns` times brings the solid pair starting at side `turns` to the left and bottom.
        int turns = 0;
        for (int side = 1; side < 4 && turns == 0; side++) {
            if (edges[side] == 0 && edges[(side + 1) % 4] == 0) {
                turns = side;
            }
        }
        if (turns == 0) {
            return null;
        }
        // The other two sides, right and top once turned, must show the timing pattern detectPure asks
        // for, before the box is copied: on a photo whose dark border makes two sides of the box solid,
        // the copies of the whole frame and its turns held 80 MB at once on a frame of 20 megapixels.
        int right = (turns + 2) % 4;
        int above = (turns + 3) % 4;
        int dimR = edges[right] + 1;
        int dimT = edges[above] + 1;
        double modR = (double) (right % 2 == 0 ? height : width) / dimR;
        double modT = (double) (above % 2 == 0 ? height : width) / dimT;
        if (dimT % 2 != 0 || dimR % 2 != 0 || dimT < 10 || dimT > 144 || dimR < 8 || dimR > 144 || Math.abs(modT - modR) > 1) {
            return null;
        }
        Bits[] stages = new Bits[turns + 1];
        stages[0] = new Bits(width, height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (image.get(left + x, top + y)) {
                    stages[0].set(x, y);
                }
            }
        }
        for (int i = 0; i < turns; i++) {
            stages[i + 1] = turnedClockwise(stages[i]);
        }
        Grid turned = detectPure(stages[turns]);
        if (turned == null) {
            return null;
        }
        P[] corners = new P[turned.corners.length];
        for (int c = 0; c < corners.length; c++) {
            P p = turned.corners[c];
            for (int i = turns - 1; i >= 0; i--) {
                p = new P(p.y, stages[i].height - 1 - p.x);
            }
            corners[c] = new P(p.x + left, p.y + top);
        }
        return new Grid(turned.bits, corners);
    }

    /** {@code bits} turned by 90 degrees clockwise: turned(x, y) = bits(y, height - 1 - x). */
    private static Bits turnedClockwise(Bits bits) {
        Bits turned = new Bits(bits.height, bits.width);
        for (int y = 0; y < turned.height; y++) {
            for (int x = 0; x < turned.width; x++) {
                if (bits.get(y, bits.height - 1 - x)) {
                    turned.set(x, y);
                }
            }
        }
        return turned;
    }

    private static Grid detectPure(Bits image, int[] box) {
        int left = box[0];
        int top = box[1];
        int width = box[2];
        int height = box[3];
        Cursor cur = new Cursor(image, left, top, 0, 1);
        if (cur.countEdges(height - 1) != 0) {
            return null;
        }
        cur.turnLeft();
        if (cur.countEdges(width - 1) != 0) {
            return null;
        }
        cur.turnLeft();
        int dimR = cur.countEdges(height - 1) + 1;
        cur.turnLeft();
        int dimT = cur.countEdges(width - 1) + 1;
        double modX = (double) width / dimT;
        double modY = (double) height / dimR;
        double mod = (modX + modY) / 2.0;
        if (dimT % 2 != 0 || dimR % 2 != 0 || dimT < 10 || dimT > 144 || dimR < 8 || dimR > 144
                || Math.abs(modX - modY) > 1
                || !image.isIn(left + modX / 2 + (dimT - 1) * mod, top + modY / 2 + (dimR - 1) * mod)) {
            return null;
        }
        Bits sampled = new Bits(dimT, dimR);
        for (int y = 0; y < dimR; y++) {
            double yOffset = top + modY / 2 + y * mod;
            for (int x = 0; x < dimT; x++) {
                if (image.get(new P(left + modX / 2 + x * mod, yOffset))) {
                    sampled.set(x, y);
                }
            }
        }
        int right = left + width - 1;
        int bottom = top + height - 1;
        return new Grid(sampled, new P[]{
                new P(left, top), new P(right, top), new P(right, bottom), new P(left, bottom)
        });
    }

    /** {@code BitMatrix::findBoundingBox}. Returns left, top, width, height. */
    private static int[] boundingBox(Bits image, int minSize) {
        int first = -1;
        int last = -1;
        int n = image.width * image.height;
        for (int i = 0; i < n; i++) {
            if (image.get(i % image.width, i / image.width)) {
                first = i;
                break;
            }
        }
        if (first < 0) {
            return null;
        }
        for (int i = n - 1; i >= 0; i--) {
            if (image.get(i % image.width, i / image.width)) {
                last = i;
                break;
            }
        }
        int top = first / image.width;
        int left = first % image.width;
        int bottom = last / image.width;
        int right = last % image.width;
        if (bottom - top + 1 < minSize) {
            return null;
        }
        for (int y = top; y <= bottom; y++) {
            for (int x = 0; x < left; x++) {
                if (image.get(x, y)) {
                    left = x;
                    break;
                }
            }
            for (int x = image.width - 1; x > right; x--) {
                if (image.get(x, y)) {
                    right = x;
                    break;
                }
            }
        }
        int width = right - left + 1;
        int height = bottom - top + 1;
        if (width < minSize || height < minSize) {
            return null;
        }
        return new int[]{left, top, width, height};
    }

    private static void detectNew(Bits image, boolean tryHarder, boolean tryRotate, List<Grid> out) {
        // zxing-cpp clears the history for every direction. The history clears what the earlier
        // direction wrote when a tracer of the next one first asks, so it reads as unvisited.
        History history = tryHarder ? History.take(image.width * image.height) : null;
        try {
            detectNew(image, tryHarder, tryRotate, out, history);
        } finally {
            if (history != null) {
                history.release();
            }
        }
    }

    private static void detectNew(Bits image, boolean tryHarder, boolean tryRotate, List<Grid> out, History history) {
        P[] dirs = tryRotate
                ? new P[]{new P(-1, 0), new P(1, 0), new P(0, -1), new P(0, 1)}
                : new P[]{new P(-1, 0)};
        Line[] lines = {new Line(), new Line(), new Line(), new Line()};
        int direction = 0;
        P center = new P(image.width / 2.0, image.height / 2.0);
        for (P dir : dirs) {
            direction++;
            P start = P.centered(P.add(P.sub(center, P.mul(center, dir)), P.mul(dir, MIN_SYMBOL_PIXELS / 2.0)));
            for (int i = 1; ; i++) {
                Tracer tracer = new Tracer(image, start, dir);
                double scalar = (i / 2) * (double) MIN_SYMBOL_PIXELS * ((i & 1) == 1 ? -1 : 1);
                tracer.p = P.add(tracer.p, P.mul(tracer.right(), scalar));
                tracer.history = history;
                tracer.direction = direction;
                if (!image.isIn(tracer.p)) {
                    break;
                }
                scan(tracer, lines, out, null);
                if (!tryHarder || out.size() >= MAX_GRIDS) {
                    break;
                }
            }
            if (!tryRotate || out.size() >= MAX_GRIDS) {
                return;
            }
        }
    }

    /**
     * {@link #detectNew} with {@code tryHarder} and {@code tryRotate}, its four directions side by
     * side. A direction ran from where the one before it stopped only for the grids it may still
     * add: each direction keeps the grids of each symbol it traces on its own, and the symbols are
     * then taken in the order of one after another while fewer than {@link #MAX_GRIDS} grids are
     * in. Each direction keeps its own visits, as the history of {@link #detectNew} does with the
     * number of the direction that wrote an entry, packed two bits a pixel.
     */
    private static void detectNewSideBySide(Bits image, List<Grid> out, java.util.function.Consumer<List<Runnable>> runAll) {
        P[] dirs = {new P(-1, 0), new P(1, 0), new P(0, -1), new P(0, 1)};
        List<List<List<Grid>>> found = new ArrayList<>(dirs.length);
        List<Runnable> directions = new ArrayList<>(dirs.length);
        for (P dir : dirs) {
            List<List<Grid>> symbols = new ArrayList<>();
            found.add(symbols);
            directions.add(() -> scanDirection(image, dir, symbols));
        }
        runAll.accept(directions);
        for (List<List<Grid>> symbols : found) {
            for (List<Grid> grids : symbols) {
                if (out.size() >= MAX_GRIDS) {
                    return;
                }
                out.addAll(grids);
            }
        }
    }

    /** One direction of {@link #detectNew}, the grids of each symbol it traces into {@code symbols}. */
    private static void scanDirection(Bits image, P dir, List<List<Grid>> symbols) {
        Line[] lines = {new Line(), new Line(), new Line(), new Line()};
        byte[] visits = new byte[(image.width * image.height + 3) / 4];
        List<Grid> out = new ArrayList<>();
        P center = new P(image.width / 2.0, image.height / 2.0);
        P start = P.centered(P.add(P.sub(center, P.mul(center, dir)), P.mul(dir, MIN_SYMBOL_PIXELS / 2.0)));
        for (int i = 1; ; i++) {
            Tracer tracer = new Tracer(image, start, dir);
            double scalar = (i / 2) * (double) MIN_SYMBOL_PIXELS * ((i & 1) == 1 ? -1 : 1);
            tracer.p = P.add(tracer.p, P.mul(tracer.right(), scalar));
            tracer.visits = visits;
            if (!image.isIn(tracer.p)) {
                break;
            }
            scan(tracer, lines, out, symbols);
            if (out.size() >= MAX_GRIDS) {
                break;
            }
        }
    }

    /** {@code symbols}, when not null, gets the grids each symbol trace adds to {@code out}. */
    private static void scan(Tracer start, Line[] lines, List<Grid> out, List<List<Grid>> symbols) {
        int follows = 0;
        Tracer first = start.copy();
        P edge = new P(0, 0);
        while (start.moveToNextWhiteAfterBlack()) {
            if (++follows > MAX_EDGE_FOLLOWS || out.size() >= MAX_GRIDS) {
                return;
            }
            for (Line line : lines) {
                line.reset();
            }
            int before = out.size();
            traceSymbol(start, first, edge, lines, out);
            if (symbols != null && out.size() > before) {
                symbols.add(List.copyOf(out.subList(before, out.size())));
            }
        }
    }

    /**
     * The history of {@link #detectNew}, one byte a pixel, all 0 when a call takes it. A thread keeps
     * one for frames up to {@link #KEPT} pixels and sets back to 0 only the entries a call wrote,
     * instead of zeroing a new array of the frame's size on every call; a larger frame gets a new
     * array as before. The garbage collector may take the kept one back when memory runs short.
     */
    /**
     * The state each pixel was left in by a tracer of the direction running now, two bits a pixel: the
     * entries an earlier direction wrote are cleared when the next one first asks. A byte a pixel, with
     * the number of the direction in it, took 20 MB at 20 megapixels; this takes 5. Kept for the next
     * call on the same thread, softly, with the entries written back to 0.
     */
    private static final class History {
        private static final ThreadLocal<java.lang.ref.SoftReference<History>> OWN = new ThreadLocal<>();

        private final byte[] states;
        private int[] written = new int[1024];
        private int count;
        private int direction;

        private History(int size) {
            states = new byte[(size + 3) / 4];
        }

        static History take(int size) {
            java.lang.ref.SoftReference<History> ref = OWN.get();
            History history = ref == null ? null : ref.get();
            if (history == null || history.states.length < (size + 3) / 4) {
                history = new History(Math.max(size, 1 << 20));
                OWN.set(new java.lang.ref.SoftReference<>(history));
            }
            return history;
        }

        /** The state a tracer of {@code direction} left pixel {@code index} in, 0 for none. */
        int seen(int index, int direction) {
            if (direction != this.direction) {
                release();
                this.direction = direction;
            }
            return states[index >> 2] >> ((index & 3) << 1) & 3;
        }

        /**
         * Leaves pixel {@code index} in {@code state}, for the direction of the last {@link #seen}. A byte is noted for
         * clearing the first time it is written, not at each write: a tracer passes the same pixels again and again.
         */
        void write(int index, int state) {
            int at = index >> 2;
            int shift = (index & 3) << 1;
            byte old = states[at];
            if (old == 0) {
                if (count == written.length) {
                    written = java.util.Arrays.copyOf(written, count * 2);
                }
                written[count++] = at;
            }
            states[at] = (byte) (old & ~(3 << shift) | state << shift);
        }

        /** Every entry written back to 0, for the next direction or the next call on this thread. */
        void release() {
            for (int i = 0; i < count; i++) {
                states[written[i]] = 0;
            }
            count = 0;
            direction = 0;
        }
    }

    /**
     * One L-shape attempt. CHECK failures return without a grid, and the scan continues.
     * {@code first} and {@code edge} are the tracer and the edge of the first line, written over at each start:
     * most starts end on that line, and a new tracer, its point, direction and edge each time were most of what the
     * trace still allocated. The first tracer is copied once its line is found, never held.
     */
    private static void traceSymbol(Tracer start, Tracer first, P edge, Line[] lines, List<Grid> out) {
        Line lineL = lines[0];
        Line lineB = lines[1];
        Line lineR = lines[2];
        Line lineT = lines[3];

        Tracer t = first.from(start);
        t.turnRight();
        t.state = 1;
        if (!t.traceLine(t.right(edge), lineL)) {
            return;
        }
        P[] corner = new P[4];
        if (!t.traceCorner(t.right(), corner, 0)) {
            return;
        }
        lineL.reverse();
        Tracer tlTracer = t.copy();

        t = start.copy();
        t.state = 1;
        t.setDirection(tlTracer.right());
        if (!t.traceLine(t.left(), lineL)) {
            return;
        }
        if (lineL.truncateIfL()) {
            t.p = lineL.last().copy();
        }
        if (!t.updateFromOrigin(corner[0])) {
            return;
        }
        P up = t.back();
        if (!t.traceCorner(t.left(), corner, 1)) {
            return;
        }

        t.state = 2;
        if (!t.traceLine(t.left(), lineB)) {
            return;
        }
        if (!t.updateFromOrigin(corner[1])) {
            return;
        }
        P right = t.front();
        if (!t.traceCorner(t.left(), corner, 2)) {
            return;
        }
        P tl = corner[0];
        P bl = corner[1];
        P br = corner[2];
        double lenL = P.distance(tl, bl) - 1;
        double lenB = P.distance(bl, br) - 1;
        if (!(lenL >= 8 && lenB >= 10 && lenB >= lenL / 4 && lenB <= lenL * 18)) {
            return;
        }
        int maxStep = (int) (lenB / 5 + 1);
        tlTracer.setDirection(right);
        if (!tlTracer.traceGaps(tlTracer.right(), lineT, maxStep, null, lenB / 2)) {
            return;
        }
        maxStep = Math.min(lineT.length() / 3, (int) (lenL / 5)) * 2;
        t.setDirection(up);
        t.state = 3;
        if (!t.traceGaps(t.left(), lineR, maxStep, lineT, 0)) {
            return;
        }
        if (!t.traceCorner(t.left(), corner, 3)) {
            return;
        }
        P tr = corner[3];
        double lenT = P.distance(tl, tr) - 1;
        double lenR = P.distance(tr, br) - 1;
        if (!(Math.abs(lenT - lenB) / lenB < 0.5 && Math.abs(lenR - lenL) / lenL < 0.5
                && lineT.size() >= 5 && lineR.size() >= 5)) {
            return;
        }
        if (!tlTracer.traceGaps(tlTracer.right(), lineT, maxStep, lineR, 0)) {
            return;
        }
        for (Line line : lines) {
            line.evaluate(1.0, false);
        }
        bl = DmGeometry.intersect(lineB, lineL);
        tl = DmGeometry.intersect(lineT, lineL);
        tr = DmGeometry.intersect(lineT, lineR);
        br = DmGeometry.intersect(lineB, lineR);
        if (!finite(bl) || !finite(tl) || !finite(tr) || !finite(br)) {
            return;
        }

        double[] splitT = split(lineT.modules(tl, tr));
        double[] splitR = split(lineR.modules(br, tr));
        int dimT = (int) splitT[0] * 2;
        int dimR = (int) splitR[0] * 2;
        double fracT = splitT[1];
        double fracR = splitR[1];
        boolean version = Versions.known(dimR, dimT);
        if (!version && Math.abs(dimT - dimR) < 10) {
            boolean versionT = Versions.known(dimT, dimT);
            boolean versionR = Versions.known(dimR, dimR);
            if (versionT ^ versionR) {
                dimT = dimR = versionT ? dimT : dimR;
            } else {
                dimT = dimR = fracR < fracT ? dimR : dimT;
            }
            version = Versions.known(dimR, dimT);
        }
        if (!version) {
            return;
        }

        P[] source = {
                movedTowards(tl, tr, bl, 0.5),
                movedTowards(tr, br, tl, 0.3),
                movedTowards(br, bl, tr, 0.5),
                movedTowards(bl, tl, br, 0.5)
        };
        P[] rectangle = {
                new P(0, 0), new P(dimT, 0), new P(dimT, dimR), new P(0, dimR)
        };
        Warp mod2Pix = Warp.between(rectangle, source);
        Grid grid = sampleAligned(start.img, dimT, dimR, mod2Pix);
        if (grid != null) {
            out.add(grid);
        }
        if (dimT > 42 && dimR > 42) {
            return;
        }
        Warp pix2Mod = Warp.between(source, rectangle);
        if (!pix2Mod.valid()) {
            return;
        }
        P topLeft = source[0];
        P topRight = source[1];
        P bottomRight = source[2];
        double[] topLut = moduleCenters(lineT, topLeft, topRight, dimT, frac -> {
            P mod = pix2Mod.apply(P.add(P.mul(topLeft, 1 - frac), P.mul(topRight, frac)));
            return mod.x;
        });
        double[] rightLut = moduleCenters(lineR, topRight, bottomRight, dimR, frac -> {
            P mod = pix2Mod.apply(P.add(P.mul(topRight, 1 - frac), P.mul(bottomRight, frac)));
            return mod.y;
        });
        if (topLut.length == 0 && rightLut.length == 0) {
            return;
        }
        Grid corrected = sampleCorrected(start.img, dimT, dimR, mod2Pix, topLut, rightLut);
        if (corrected != null) {
            out.add(corrected);
        }
    }

    private static boolean finite(P p) {
        return p != null && Double.isFinite(p.x) && Double.isFinite(p.y);
    }

    /** Integer part and absolute fractional part, as {@code splitDouble}. */
    private static double[] split(double value) {
        if (!Double.isFinite(value) || value == 0.0) {
            return new double[]{0, Double.POSITIVE_INFINITY};
        }
        int rounded = (int) Math.round(value);
        return new double[]{rounded, Math.abs(value - rounded)};
    }

    private static P movedTowards(P a, P b1, P b2, double distance) {
        P direction = P.normalized(P.add(P.normalized(P.sub(b1, a)), P.normalized(P.sub(b2, a))));
        return P.add(a, P.mul(direction, distance));
    }

    private static final int[] L = {-1, 0};
    private static final int[] R = {1, 0};
    private static final int[] U = {0, -1};
    private static final int[] D = {0, 1};
    private static final int[][] NONE = {};

    /**
     * The alignment-pattern sampling at the end of zxing-cpp's {@code Scan}: every corner and every
     * crossing of the alignment patterns (the solid and the timing lines between data regions) is
     * looked for with {@link LocalGrid#findPattern} around its {@code mod2Pix} estimate, and each
     * region between four of them is sampled with its own transform. A crossing that is not found
     * is projected with {@code mod2Pix}, so a flat symbol samples as before.
     */
    private static Grid sampleAligned(Bits image, int dimT, int dimR, Warp mod2Pix) {
        int[] block = DmDecoder.dataBlockSize(dimR, dimT);
        if (block == null || !mod2Pix.valid()) {
            return null;
        }
        int[] apX = new int[dimT / (block[0] + 2) + 1];
        int[] apY = new int[dimR / (block[1] + 2) + 1];
        for (int i = 0; i < apX.length; i++) {
            apX[i] = i * (block[0] + 2);
        }
        for (int i = 0; i < apY.length; i++) {
            apY[i] = i * (block[1] + 2);
        }
        apX[apX.length - 1] = dimT - 1;
        apY[apY.length - 1] = dimR - 1;
        int nx = apX.length - 1;
        int ny = apY.length - 1;
        P[][] ap = new P[apY.length][apX.length];
        for (int y = 0; y <= ny; y++) {
            for (int x = 0; x <= nx; x++) {
                int mx = apX[x];
                int my = apY[y];
                P found;
                if (x == 0 && y == 0) { // top-left
                    found = findAlignment(image, mod2Pix, mx, my, dimT, dimR, 2, 0, 4, new int[]{1, 0}, new int[][]{R},
                            new int[]{0, 0}, new int[][]{D}, new int[]{-1, -1}, new int[][]{D, R});
                } else if (x == nx && y == 0) { // top-right
                    found = findAlignment(image, mod2Pix, mx, my, dimT, dimR, -1, 1, 4, new int[]{0, 0}, new int[][]{L, D},
                            new int[]{0, 0}, NONE, new int[]{1, -1}, new int[][]{D, L});
                } else if (x == nx && y == ny) { // bottom-right
                    found = findAlignment(image, mod2Pix, mx, my, dimT, dimR, 0, -2, 4, new int[]{0, -1}, new int[][]{U},
                            new int[]{0, 0}, new int[][]{L}, new int[]{1, 1}, new int[][]{U, L});
                } else if (x == 0 && y == ny) { // bottom-left
                    found = findAlignment(image, mod2Pix, mx, my, dimT, dimR, 1, -1, 4, new int[]{0, 0}, NONE,
                            new int[]{0, 0}, new int[][]{U, R}, new int[]{-1, 1}, new int[][]{U, R});
                } else if (x == 0) { // left
                    found = findAlignment(image, mod2Pix, mx, my, dimT, dimR, 2, 0, 3, new int[]{1, 0}, new int[][]{R},
                            new int[]{0, -1}, new int[][]{U, D, R}, new int[]{0, 0}, NONE);
                } else if (x == nx) { // right
                    found = findAlignment(image, mod2Pix, mx, my, dimT, dimR, -1, 0, 3, new int[]{0, 0}, new int[][]{L, U, D},
                            new int[]{0, -1}, new int[][]{L}, new int[]{0, 0}, NONE);
                } else if (y == 0) { // top
                    found = findAlignment(image, mod2Pix, mx, my, dimT, dimR, -1, 0, 3, new int[]{-1, 0}, new int[][]{L, R, D},
                            new int[]{0, 0}, new int[][]{D}, new int[]{0, 0}, NONE);
                } else if (y == ny) { // bottom
                    found = findAlignment(image, mod2Pix, mx, my, dimT, dimR, -1, -1, 3, new int[]{-1, -1}, new int[][]{U},
                            new int[]{0, 0}, new int[][]{L, R, U}, new int[]{0, 0}, NONE);
                } else { // center
                    found = findAlignment(image, mod2Pix, mx, my, dimT, dimR, -1, 0, 3, new int[]{-1, 0}, new int[][]{L, R, U, D},
                            new int[]{0, -1}, new int[][]{L, R, U, D}, new int[]{0, 0}, NONE);
                }
                // A crossing that is not found falls back to the flat projection.
                ap[y][x] = found != null ? found : mod2Pix.apply(P.centered(mx, my));
            }
        }
        List<Roi> rois = new ArrayList<>();
        for (int y = 0; y < ny; y++) {
            for (int x = 0; x < nx; x++) {
                int x0 = apX[x];
                int x1 = apX[x + 1];
                int y0 = apY[y];
                int y1 = apY[y + 1];
                P[] modules = {
                        new P(x0 + 0.5, y0 + 0.5), new P(x1 + 0.5, y0 + 0.5),
                        new P(x1 + 0.5, y1 + 0.5), new P(x0 + 0.5, y1 + 0.5)
                };
                P[] pixels = {ap[y][x], ap[y][x + 1], ap[y + 1][x + 1], ap[y + 1][x]};
                rois.add(new Roi(x == 0 ? 0 : x0, x == nx - 1 ? dimT : x1, y == 0 ? 0 : y0, y == ny - 1 ? dimR : y1,
                        Warp.between(modules, pixels)));
            }
        }
        return sample(image, dimT, dimR, rois);
    }

    private static P findAlignment(Bits image, Warp mod2Pix, int mx, int my, int dimT, int dimR, int offsetX, int offsetY,
                                   int radius, int[] timingStart, int[][] timingDirs, int[] blackStart, int[][] blackDirs,
                                   int[] whiteStart, int[][] whiteDirs) {
        LocalGrid grid = new LocalGrid(image, mod2Pix, mx, my, dimT, dimR, offsetX, offsetY);
        if (!grid.findPattern(radius, timingStart, timingDirs, blackStart, blackDirs, whiteStart, whiteDirs)) {
            return null;
        }
        P at = grid.origin();
        return finite(at) ? at : null;
    }

    /** Modules {@code [x0, x1) × [y0, y1)} and the transform that samples them, zxing-cpp's {@code ROI}. */
    private record Roi(int x0, int x1, int y0, int y1, Warp mod2Pix) {
    }

    static Grid sample(Bits image, int width, int height, Warp mod2Pix) {
        return sample(image, width, height, List.of(new Roi(0, width, 0, height, mod2Pix)));
    }

    /** {@code SampleGrid} over regions of interest. */
    private static Grid sample(Bits image, int width, int height, List<Roi> rois) {
        if (width <= 0 || height <= 0) {
            return null;
        }
        for (Roi roi : rois) {
            Warp m = roi.mod2Pix;
            if (!m.valid() || !inside(image, m, roi.x0, roi.y0) || !inside(image, m, roi.x1 - 1, roi.y0)
                    || !inside(image, m, roi.x1 - 1, roi.y1 - 1) || !inside(image, m, roi.x0, roi.y1 - 1)) {
                return null;
            }
        }
        Bits sampled = new Bits(width, height);
        for (Roi roi : rois) {
            for (int y = roi.y0; y < roi.y1; y++) {
                for (int x = roi.x0; x < roi.x1; x++) {
                    P at = roi.mod2Pix.apply(P.centered(x, y));
                    if (!image.isIn(at)) {
                        return null;
                    }
                    if (image.get(at)) {
                        sampled.set(x, y);
                    }
                }
            }
        }
        return new Grid(sampled, new P[]{
                projectCorner(rois, 0, 0),
                projectCorner(rois, width, 0),
                projectCorner(rois, width, height),
                projectCorner(rois, 0, height)
        });
    }

    /** The corner through the first region that contains it, as {@code projectCorner} in {@code SampleGrid}. */
    private static P projectCorner(List<Roi> rois, int x, int y) {
        for (Roi roi : rois) {
            if (roi.x0 <= x && x <= roi.x1 && roi.y0 <= y && y <= roi.y1) {
                return pixelCorner(roi.mod2Pix, x, y);
            }
        }
        return new P(0, 0);
    }

    private static boolean inside(Bits image, Warp mod2Pix, int x, int y) {
        return image.isIn(mod2Pix.apply(P.centered(x, y)));
    }

    private static P pixelCorner(Warp mod2Pix, int x, int y) {
        P at = mod2Pix.apply(x, y);
        return new P(at.x + 0.5, at.y + 0.5);
    }

    private static Grid sampleCorrected(Bits image, int width, int height, Warp mod2Pix, double[] top, double[] right) {
        if (!mod2Pix.valid()) {
            return null;
        }
        Bits sampled = new Bits(width, height);
        for (int y = 0; y < height; y++) {
            double moduleY = lookup(right, y);
            for (int x = 0; x < width; x++) {
                P at = mod2Pix.apply(lookup(top, x), moduleY);
                if (!image.isIn(at)) {
                    return null;
                }
                if (image.get(at)) {
                    sampled.set(x, y);
                }
            }
        }
        return new Grid(sampled, new P[]{
                pixelCorner(mod2Pix, 0, 0),
                pixelCorner(mod2Pix, width, 0),
                pixelCorner(mod2Pix, width, height),
                pixelCorner(mod2Pix, 0, height)
        });
    }

    private static double lookup(double[] table, int index) {
        if (table == null || table.length == 0) {
            return index + 0.5;
        }
        return table[index];
    }

    @FunctionalInterface
    private interface ModuleMap {
        double map(double edgeFraction);
    }

    /** {@code BuildModuleCenterLUT}. Empty when the edge is close enough to uniform. */
    private static double[] moduleCenters(Line points, P start, P end, int modules, ModuleMap edgeToModule) {
        if (points.size() < 5 || modules < 2) {
            return new double[0];
        }
        P edge = P.sub(end, start);
        double edgeLength = P.length(edge);
        if (edgeLength == 0.0) {
            return new double[0];
        }
        P unit = P.normalized(edge);
        double moduleSize = edgeLength / modules;
        double[] projected = new double[points.size()];
        for (int i = 0; i < points.size(); i++) {
            projected[i] = P.dot(P.sub(points.point(i), start), unit);
        }
        boolean startsWithGap = false;
        if (projected[0] > projected[projected.length - 1]) {
            for (int i = 0, j = projected.length - 1; i < j; i++, j--) {
                double swap = projected[i];
                projected[i] = projected[j];
                projected[j] = swap;
            }
            startsWithGap = true;
        }
        double unitPixel = P.length(P.bresenham(edge));
        double gapThreshold = 1.4 * unitPixel;
        List<Double> gapMids = new ArrayList<>();
        for (int i = 1; i < projected.length; i++) {
            if (projected[i] - projected[i - 1] > gapThreshold) {
                double mid = (projected[i] + projected[i - 1]) / 2.0;
                if (gapMids.isEmpty() || mid - gapMids.get(gapMids.size() - 1) > 0.75 * 2 * moduleSize) {
                    gapMids.add(mid);
                }
            }
        }
        if (gapMids.isEmpty()) {
            return new double[0];
        }
        int[] moduleIndex = new int[gapMids.size()];
        double gapFlag = startsWithGap ? 1 : 0;
        moduleIndex[0] = (int) Math.round((gapMids.get(0) / moduleSize - (1.5 + gapFlag)) / 2.0) * 2 + 1 + (int) gapFlag;
        for (int i = 1; i < gapMids.size(); i++) {
            int jumps = Math.max(1, (int) Math.round((gapMids.get(i) - gapMids.get(i - 1)) / (2 * moduleSize)));
            moduleIndex[i] = moduleIndex[i - 1] + jumps * 2;
        }
        int knots = gapMids.size() + 2;
        double[] at = new double[knots];
        double[] corrected = new double[knots];
        for (int k = 0; k < gapMids.size(); k++) {
            at[k + 1] = moduleIndex[k] + 0.5;
            corrected[k + 1] = edgeToModule.map(gapMids.get(k) / edgeLength);
        }
        at[knots - 1] = modules;
        corrected[knots - 1] = modules;
        double deviation = 0;
        for (int i = 0; i < knots; i++) {
            deviation = Math.max(deviation, Math.abs(at[i] - corrected[i]));
        }
        if (!(deviation >= 0.5)) {
            return new double[0];
        }
        double[] centers = new double[modules];
        int knot = 0;
        for (int i = 0; i < modules; i++) {
            double center = i + 0.5;
            while (knot + 1 < knots - 1 && at[knot + 1] < center) {
                knot++;
            }
            double span = at[knot + 1] - at[knot];
            if (span < 0.1) {
                return new double[0];
            }
            double t = (center - at[knot]) / span;
            centers[i] = corrected[knot] + t * (corrected[knot + 1] - corrected[knot]);
        }
        return centers;
    }

    /** Integer cursor used by {@code DetectPure}. */
    private static final class Cursor {
        private final Bits image;
        private int x;
        private int y;
        private int dx;
        private int dy;

        Cursor(Bits image, int x, int y, int dx, int dy) {
            this.image = image;
            this.x = x;
            this.y = y;
            this.dx = dx;
            this.dy = dy;
        }

        void turnLeft() {
            int nextX = dy;
            int nextY = -dx;
            dx = nextX;
            dy = nextY;
        }

        int countEdges(int range) {
            int count = 0;
            while (range > 0) {
                int steps = stepToEdge(range);
                if (steps == 0) {
                    break;
                }
                range -= steps;
                count++;
            }
            return count;
        }

        private int stepToEdge(int range) {
            int steps = 0;
            int level = value(x, y);
            int remaining = 1;
            while (remaining > 0 && steps < range && level != -1) {
                steps++;
                int next = value(x + steps * dx, y + steps * dy);
                if (level != next) {
                    level = next;
                    remaining--;
                }
            }
            x += steps * dx;
            y += steps * dy;
            return remaining == 0 ? steps : 0;
        }

        private int value(int px, int py) {
            if (px < 0 || py < 0 || px >= image.width || py >= image.height) {
                return -1;
            }
            return image.get(px, py) ? 1 : 0;
        }
    }

    /** Float cursor plus the edge trace from {@code EdgeTracer}. */
    private static final class Tracer {
        private enum Step {FOUND, OPEN, CLOSED}

        final Bits img;
        P p;
        P d;
        /** Pixels passed in this scan direction: the direction number times four, plus the state. */
        History history;
        int direction;
        /** The visits of this direction alone, two bits a pixel holding the state, when the directions run side by side. */
        byte[] visits;
        int state;

        Tracer(Bits image, P origin, P direction) {
            img = image;
            p = origin.copy();
            setDirection(direction);
        }

        /** A copy of {@code other}, its point and direction its own. */
        private Tracer(Tracer other) {
            img = other.img;
            p = other.p.copy();
            d = other.d.copy();
            history = other.history;
            direction = other.direction;
            visits = other.visits;
            state = other.state;
        }

        Tracer copy() {
            return new Tracer(this);
        }

        /**
         * This tracer, of the same image, made the copy {@code other.copy()} would be, its point and direction
         * written over: nobody else holds them, for a line, a corner and a copy each take a copy, and a new
         * direction comes in a new point.
         */
        Tracer from(Tracer other) {
            p.set(other.p);
            d.set(other.d);
            history = other.history;
            direction = other.direction;
            visits = other.visits;
            state = other.state;
            return this;
        }

        void setDirection(P direction) {
            d = P.bresenham(direction);
        }

        /**
         * Moves {@code scale} steps of the direction, in place, not with two new points a step. No one else holds
         * {@code p}: a line, a corner and a copy of the tracer each take a copy of it.
         */
        void step(double scale) {
            p.x = p.x + d.x * scale;
            p.y = p.y + d.y * scale;
        }

        P front() {
            return d.copy();
        }

        P back() {
            return P.neg(d);
        }

        P left() {
            return P.left(d);
        }

        P right() {
            return P.right(d);
        }

        /** {@link #right()} into {@code into}. */
        P right(P into) {
            double x = -d.y;
            into.y = d.x;
            into.x = x;
            return into;
        }

        /** {@code d = right()}, in place: the direction is the tracer's own, as {@link #from} says. */
        void turnRight() {
            right(d);
        }

        boolean moveToNextWhiteAfterBlack() {
            EdgeCounter counter = new EdgeCounter(img, P.trunc(p.x), P.trunc(p.y), P.trunc(d.x), P.trunc(d.y));
            int steps = counter.next(Integer.MAX_VALUE);
            if (steps == 0) {
                return false;
            }
            step(steps);
            if (img.value(p) == 0) {
                return true;
            }
            steps = counter.next(Integer.MAX_VALUE);
            if (steps == 0) {
                return false;
            }
            step(steps);
            return img.isIn(p);
        }

        boolean traceLine(P edge, Line line) {
            line.setInward(edge);
            while (true) {
                line.add(p);
                if (line.size() % 50 == 10 && !updateFromCentroid(line)) {
                    return false;
                }
                Step stepped = traceStep(edge, 1, line.valid());
                if (stepped != Step.FOUND) {
                    return stepped == Step.OPEN && line.size() > 1 && updateFromCentroid(line);
                }
            }
        }

        boolean traceGaps(P edge, Line line, int maxStep, Line finish, double minDistance) {
            line.setInward(edge);
            int gaps = 0;
            int taken = 0;
            int perGap = maxStep;
            P previous = new P(0, 0);
            while (true) {
                boolean stuck = previous.x == p.x && previous.y == p.y;
                previous.set(p);
                int limit = (gaps == 0 ? 2 : gaps + 1) * perGap;
                boolean tooFar = taken > limit;
                taken++;
                if (stuck || tooFar) {
                    return false;
                }
                if (line.valid() && line.signedDistance(p) < -5 && (!line.evaluate() || line.signedDistance(p) < -5)) {
                    return false;
                }
                if (line.valid() && line.signedDistance(p) > 3) {
                    P normal = line.normal();
                    if (Math.abs(P.dot(P.normalized(d), normal)) > 0.7) {
                        return false;
                    }
                    if (!line.evaluate(1.5, false)) {
                        return false;
                    }
                    P projected = line.project(p);
                    P last = line.project(line.last());
                    int guard = 0;
                    while (P.distance(projected, last) < 1 && guard++ < 8) {
                        projected = P.add(projected, d);
                    }
                    p = P.centered(projected);
                } else {
                    P delta = line.isEmpty() ? new P(0, 0) : P.sub(p, line.last());
                    double along = line.isEmpty() ? 0 : P.dot(P.main(d), delta);
                    line.add(p);
                    if (along > 1 || P.maxAbs(delta) >= 2) {
                        gaps++;
                        if (gaps >= 2 || line.size() > 5) {
                            if (!updateFromLine(line)) {
                                return false;
                            }
                            if (minDistance > 0 && gaps >= 4 && P.distance(p, line.first()) > minDistance) {
                                line.pop();
                                return true;
                            }
                        }
                    } else if (gaps == 0 && line.size() >= 2L * maxStep) {
                        return false;
                    }
                }
                if (finish != null && finish.valid()) {
                    maxStep = Math.min(maxStep, (int) finish.signedDistance(p));
                }
                Step stepped = traceStep(edge, maxStep, line.valid());
                if (stepped != Step.FOUND) {
                    return stepped == Step.OPEN && finish != null && finish.valid()
                            && (int) finish.signedDistance(p) <= maxStep + 1;
                }
            }
        }

        boolean traceCorner(P direction, P[] corners, int slot) {
            step(1);
            corners[slot] = p.copy();
            P previous = d;
            d = direction;
            traceStep(P.mul(previous, -1), 2, false);
            return img.isIn(corners[slot]) && img.isIn(p);
        }

        /**
         * The direction from {@code origin} to the point, kept near the old one. Written out on doubles in the
         * operations and order of {@code P.sub}, {@code P.main}, {@code P.mul} and {@code P.add}, into the one
         * new direction, where these made six points.
         */
        private boolean updateFromOrigin(P origin) {
            double oldX = d.x;
            double oldY = d.y;
            d = P.bresenham(p.x - origin.x, p.y - origin.y);
            if (d.x * oldX + d.y * oldY < 0) {
                return false;
            }
            boolean oldAlongX = Math.abs(oldX) > Math.abs(oldY);
            double mainOldX = oldAlongX ? oldX : 0;
            double mainOldY = oldAlongX ? 0 : oldY;
            if (Math.abs(d.x) == Math.abs(d.y)) {
                d.x = mainOldX + (d.x - mainOldX) * 0.99;
                d.y = mainOldY + (d.y - mainOldY) * 0.99;
            } else {
                boolean alongX = Math.abs(d.x) > Math.abs(d.y);
                double mainX = alongX ? d.x : 0;
                double mainY = alongX ? 0 : d.y;
                if (!(mainX == mainOldX && mainY == mainOldY)) {
                    d.x = mainOldX + mainX * 0.99;
                    d.y = mainOldY + mainY * 0.99;
                }
            }
            return true;
        }

        private boolean updateFromLine(Line line) {
            if (!line.evaluate(1.5, false) || line.isEmpty()) {
                return false;
            }
            P origin = P.add(P.sub(p, line.project(p)), line.first());
            return updateFromOrigin(origin);
        }

        private boolean updateFromCentroid(Line line) {
            if (line.isEmpty()) {
                return false;
            }
            return updateFromOrigin(line.centroid());
        }

        /**
         * The point arithmetic is written out on doubles, in the same operations and order as
         * {@code P.add}, {@code P.mul} and {@code P.sub}, so the walk is the same and allocates
         * nothing per probe; the point found is written into {@code p}, as {@link #step} does.
         */
        private Step traceStep(P edge, int maxStep, boolean goodDirection) {
            boolean horizontal = Math.abs(edge.x) > Math.abs(edge.y);
            double outX = horizontal ? edge.x : 0;
            double outY = horizontal ? 0 : edge.y;
            int breadthLimit = maxStep == 1 ? 2 : (goodDirection ? 1 : 3);
            for (int breadth = 1; breadth <= breadthLimit; breadth++) {
                for (int step = 1; step <= maxStep; step++) {
                    int lateral = 2 * (step / 4 + 1) * breadth;
                    // A probe that passes the outward test always returns, so the probes a narrower
                    // breadth already made all failed and give the same answer again: skip them.
                    int first = breadth == 1 ? 0 : 2 * (step / 4 + 1) * (breadth - 1) + 1;
                    for (int i = first; i <= lateral; i++) {
                        double side = (i & 1) == 1 ? (i + 1) / 2.0 : -i / 2.0;
                        double atX = (p.x + d.x * step) + outX * side;
                        double atY = (p.y + d.y * step) + outY * side;
                        if (img.value(atX + outX, atY + outY) != 1) {
                            continue;
                        }
                        int outwardSteps = Math.max(maxStep, 3);
                        for (int j = 0; j < outwardSteps && img.isIn(atX, atY); j++) {
                            if (img.value(atX, atY) == 0) {
                                double nextX = Math.floor(atX) + 0.5;
                                double nextY = Math.floor(atY) + 0.5;
                                if (nextX == p.x && nextY == p.y) {
                                    return Step.CLOSED;
                                }
                                p.x = nextX;
                                p.y = nextY;
                                if ((history != null || visits != null) && maxStep == 1) {
                                    int hx = P.trunc(p.x);
                                    int hy = P.trunc(p.y);
                                    if (hx >= 0 && hy >= 0 && hx < img.width && hy < img.height) {
                                        int index = hy * img.width + hx;
                                        if (visits != null) {
                                            int shift = (index & 3) << 1;
                                            int seen = visits[index >> 2] >> shift & 3;
                                            if (seen == state) {
                                                return Step.CLOSED;
                                            }
                                            visits[index >> 2] = (byte) (visits[index >> 2] & ~(3 << shift) | state << shift);
                                        } else {
                                            int seen = history.seen(index, direction);
                                            if (seen == state) {
                                                return Step.CLOSED;
                                            }
                                            history.write(index, state);
                                        }
                                    }
                                }
                                return Step.FOUND;
                            }
                            atX = atX - outX;
                            atY = atY - outY;
                            if (img.value(atX - d.x, atY - d.y) == 1) {
                                atX = atX - d.x;
                                atY = atY - d.y;
                            }
                        }
                        return Step.CLOSED;
                    }
                }
            }
            return Step.OPEN;
        }
    }

    /** {@code FastEdgeToEdgeCounter}, walking one black/white run. */
    private static final class EdgeCounter {
        private final Bits image;
        private final int dx;
        private final int dy;
        private final boolean originBlack;
        /**
         * Whether the walk starts inside the image. Then every step up to {@link #stepsToBorder}
         * stays inside it, as dx and dy are -1, 0 or 1, and the walk reads the array directly.
         */
        private final boolean inside;
        private int x;
        private int y;
        private int stepsToBorder;

        EdgeCounter(Bits image, int x, int y, int dx, int dy) {
            this.image = image;
            this.x = x;
            this.y = y;
            this.dx = dx;
            this.dy = dy;
            inside = image.isIn(x, y);
            originBlack = inside && image.get(x, y);
            int maxX = dx == 0 ? Integer.MAX_VALUE : (dx > 0 ? image.width - 1 - x : x);
            int maxY = dy == 0 ? Integer.MAX_VALUE : (dy > 0 ? image.height - 1 - y : y);
            stepsToBorder = Math.min(maxX, maxY);
        }

        int next(int range) {
            int maxSteps = Math.min(stepsToBorder, range);
            int steps = 0;
            if (inside) {
                // From inside, x + steps * dx and y + steps * dy stay in the image for every step up to
                // stepsToBorder, so the words are read directly. A walk that ended past the border left
                // stepsToBorder below 0 and reads nothing.
                long[] words = image.words;
                int stride = image.stride;
                long origin = originBlack ? 1L : 0L;
                int px = x;
                int py = y;
                while (true) {
                    if (++steps > maxSteps) {
                        if (maxSteps != stepsToBorder) {
                            return 0;
                        }
                        break;
                    }
                    px += dx;
                    py += dy;
                    if ((words[py * stride + (px >>> 6)] >>> px & 1L) != origin) {
                        break;
                    }
                }
            } else {
                while (true) {
                    if (++steps > maxSteps) {
                        if (maxSteps != stepsToBorder) {
                            return 0;
                        }
                        break;
                    }
                    int nx = x + steps * dx;
                    int ny = y + steps * dy;
                    boolean black = image.isIn(nx, ny) && image.get(nx, ny);
                    if (black != originBlack) {
                        break;
                    }
                }
            }
            x += steps * dx;
            y += steps * dy;
            stepsToBorder -= steps;
            return steps;
        }
    }
}
