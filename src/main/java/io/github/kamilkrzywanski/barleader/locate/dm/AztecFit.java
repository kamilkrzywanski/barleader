/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import static io.github.kamilkrzywanski.barleader.locate.dm.GridPattern.QUIET;

import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.SymbolDetails;
import io.github.kamilkrzywanski.barleader.decode.Decoded;
import io.github.kamilkrzywanski.barleader.image.BoxMean;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.locate.dm.AztecDetector.Found;
import io.github.kamilkrzywanski.barleader.locate.dm.AztecDetector.Symbol;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Bits;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.P;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Warp;
import io.github.kamilkrzywanski.barleader.locate.dm.QrConcentric.Ring;

import java.util.ArrayList;
import java.util.List;

/**
 * Aztec Codes read from the gray image, where they are small or blurred, or printed or photographed so that their rows
 * do not lie even. {@link AztecDetector} lays the grid of the whole symbol by its bullseye alone, and over many times
 * the bullseye a small error of it is a module at the edge. Here the bullseye is fitted to the gray, the modules around it
 * tell the size, and the grid grows from there a third at a time, each time to where the middles of its modules stand out
 * most from the gray around them. The modules are then decoded as they are, bent and with their blur taken out
 * ({@link GridFit}). The error correction decides whether it is a symbol.
 */
public final class AztecFit {
    /** The copies whose black matrices are searched for bullseyes besides that of the frame, and their least shorter side. */
    private static final int MOST_HALVED = 3;
    private static final int LEAST_SIDE = 60;
    /** The windows, as their radius in pixels, of thresholds that show a bullseye whose light rings a blur fills, on the first copy of at most so many pixels and on those after it. */
    private static final int[] WINDOWS = {4, 3, 3};
    private static final long LARGEST = 1_000_000;
    /** The most bullseyes tried. */
    private static final int MOST_RINGS = 24;
    /** The sizes, in that of the bullseye found, and the turns to a quarter at which it is fitted first. */
    private static final double[] SIZES = {0.85, 1, 1.18};
    private static final int TURNS = 12;
    /** How well the gray has to agree with a bullseye. */
    private static final double LEAST = 0.6;
    /** The modules a side that hold the mode message of any symbol, and some around it. */
    private static final int AROUND = 17;
    /** How many modules each way the light of those is taken from, and before their blur is taken out. */
    private static final int[] LIGHT = {3, 5, 7};
    private static final int WIDE_LIGHT = 8;
    /** The fewest words of a symbol that check the others, as each has. */
    private static final int CHECKED = 3;
    /** How much farther from the middle the grid reaches with each step. */
    private static final double GROWTH = 1.35;
    /** How many modules each way the gray around a module is taken from. */
    private static final double WINDOW = 3.5;

    private final FitFrame frame;
    private final List<Found> found = new ArrayList<>();

    private AztecFit(GrayU8 gray, List<List<ImagePoint>> read) {
        frame = new FitFrame(gray, read);
    }

    /** The Aztec Codes of {@code gray}, whose trace matrix is {@code matrix}, with no bullseye in the corners of a symbol already {@code read}; only the first without {@code all}. */
    public static List<Found> read(GrayU8 gray, TraceMatrix matrix, List<List<ImagePoint>> read, boolean all) {
        if (gray.width < 11 || gray.height < 11) {
            return List.of();
        }
        AztecFit fit = new AztecFit(gray, read);
        List<Ring> rings = new ArrayList<>();
        FitFrame.add(rings, matrix.centres(), 0);
        int side = Math.min(gray.width, gray.height);
        for (int level = 1; level <= MOST_HALVED && side >> level >= LEAST_SIDE; level++) {
            FitFrame.add(rings, AztecDetector.findCenters(DmBinarizer.blackMatrix(fit.frame.copy(level))), level);
        }
        int level = 0;
        while ((long) gray.width * gray.height >> 2 * level > LARGEST) {
            level++;
        }
        for (int i = 0; i < WINDOWS.length && level < FitFrame.LEVELS && side >> level >= LEAST_SIDE; i++, level++) {
            FitFrame.add(rings, AztecDetector.findCenters(FitFrame.belowMean(fit.frame.copy(level), WINDOWS[i])), level);
        }
        rings.removeIf(fit.frame::used);
        for (Ring ring : rings.subList(0, Math.min(MOST_RINGS, rings.size()))) {
            if (!all && !fit.found.isEmpty()) {
                break;
            }
            if (!fit.frame.used(ring)) {
                fit.read(ring);
            }
        }
        return fit.found;
    }

    /** Reads the symbol around a bullseye whose seven middle modules are as wide as {@code ring}. */
    private void read(Ring ring) {
        int level = FitFrame.level(ring.size / 7);
        GrayU8 gray = frame.copy(level);
        double module = ring.size / 7 / (1 << level);
        GridFit eye = turned(gray, ring.x / (1 << level), ring.y / (1 << level), module);
        eye.climb(gray, 0.5 * module, 0.03 * module, false);
        if (eye.agreement < LEAST) {
            return;
        }
        Symbol symbol = symbol(gray, eye);
        if (symbol == null) {
            // The mode message of a full symbol lies two rings farther out, where an error of the smaller bullseye is larger.
            Warp warp = parallelogram(eye);
            P[] corners = square(0, 6.5);
            for (int i = 0; i < 4; i++) {
                corners[i] = warp.apply(corners[i].x, corners[i].y);
            }
            eye = new GridFit(AztecPattern.FULL_BULLSEYE, square(6.5, 6.5), corners, -1);
            eye.climb(gray, 0.5 * module, 0.03 * module, false);
            symbol = eye.agreement < LEAST ? null : symbol(gray, eye);
        }
        if (symbol == null || AztecDecoder.checkWords(symbol.compact(), symbol.layers(), symbol.dataBlocks()) < CHECKED) {
            return;
        }
        GridPattern pattern = AztecPattern.of(symbol.compact(), symbol.dimension());
        Warp warp = grown(gray, pattern, eye, symbol, module);
        Decoded decoded = GridFit.decode(gray, pattern, warp, symbol::decode);
        if (decoded == null) {
            Symbol expected = symbol;
            decoded = GridFit.retry(gray, pattern, warp, (bits, weak) -> {
                Symbol fitted = AztecDetector.symbol(bits);
                if (fitted == null || fitted.turns() != 0 || fitted.mirror() || fitted.compact() != expected.compact()
                        || fitted.layers() != expected.layers() || fitted.dataBlocks() != expected.dataBlocks()
                        || fitted.readerInitialisation() != expected.readerInitialisation()) {
                    return null;
                }
                return AztecDecoder.decodeContent(bits, fitted.compact(), fitted.layers(), fitted.dataBlocks(), weak);
            });
        }
        if (decoded == null || decoded.text().isBlank()) {
            return;
        }
        List<ImagePoint> corners = FitFrame.corners(warp, pattern.width, pattern.height, level);
        SymbolDetails details = decoded.details();
        found.add(new Found(decoded.text(), decoded.bytes(), corners, FitFrame.degrees(corners),
                new SymbolDetails(details.identifier(), details.ecis(), details.sequence(), symbol.readerInitialisation())));
        frame.take(corners);
    }

    /** The bullseye of nine modules around {@code x}, {@code y} at the size and turn where the gray agrees best. */
    private static GridFit turned(GrayU8 gray, double x, double y, double module) {
        GridFit best = null;
        for (double size : SIZES) {
            for (int turn = 0; turn < TURNS; turn++) {
                double angle = Math.PI / 2 * turn / TURNS;
                double cos = Math.cos(angle) * size * module;
                double sin = Math.sin(angle) * size * module;
                P[] at = square(0, 4.5);
                for (int i = 0; i < 4; i++) {
                    at[i] = new P(x + cos * at[i].x - sin * at[i].y, y + sin * at[i].x + cos * at[i].y);
                }
                GridFit here = new GridFit(AztecPattern.BULLSEYE, square(4.5, 4.5), at, -1);
                here.agreement = here.agreement(gray, true);
                if (best == null || here.agreement > best.agreement) {
                    best = here;
                }
            }
        }
        return best;
    }

    /** What the modules around the bullseye {@code eye} tell of the symbol, as they are and with their blur taken out; null without. */
    private static Symbol symbol(GrayU8 gray, GridFit eye) {
        int reach = eye.pattern.width / 2;
        Warp warp = eye.warp();
        double[][] modules = new double[AROUND][AROUND];
        int[][] known = new int[AROUND][AROUND];
        for (int y = 0; y < AROUND; y++) {
            for (int x = 0; x < AROUND; x++) {
                int u = x - AROUND / 2;
                int v = y - AROUND / 2;
                double sum = 0;
                for (int i = 0; i < 9; i++) {
                    P at = warp.apply(u + reach + 0.5 + 0.2 * (i % 3 - 1), v + reach + 0.5 + 0.2 * (i / 3 - 1));
                    sum += GridPattern.gray(gray, at.x, at.y);
                }
                modules[y][x] = sum / 9;
                if (Math.max(Math.abs(u), Math.abs(v)) <= reach) {
                    known[y][x] = eye.pattern.known[v + reach + QUIET][u + reach + QUIET];
                }
            }
        }
        for (int light : LIGHT) {
            Symbol symbol = symbol(new GridUnblur.Darkness(modules, light).dark);
            if (symbol != null) {
                return symbol;
            }
        }
        double[][] dark = new GridUnblur.Darkness(modules, WIDE_LIGHT).dark;
        for (int size = 1; size <= 2; size++) {
            double[][] sharp = GridUnblur.sharpened(dark, known, null, size);
            Symbol symbol = sharp == null ? null : symbol(sharp);
            if (symbol != null) {
                return symbol;
            }
        }
        return null;
    }

    private static Symbol symbol(double[][] dark) {
        Bits bits = new Bits(AROUND, AROUND);
        for (int y = 0; y < AROUND; y++) {
            for (int x = 0; x < AROUND; x++) {
                if (dark[y][x] > 0) {
                    bits.set(x, y);
                }
            }
        }
        return AztecDetector.symbol(bits);
    }

    /** The corners of the square {@code reach} modules each way around {@code middle}, {@code middle}, clockwise from its top left. */
    private static P[] square(double middle, double reach) {
        double near = middle - reach;
        double far = middle + reach;
        return new P[]{new P(near, near), new P(far, near), new P(far, far), new P(near, far)};
    }

    /** Where the modules around the middle of {@code eye}, its 0, 0, are, by the parallelogram nearest to it: the perspective over so few modules is mostly noise. */
    private static Warp parallelogram(GridFit eye) {
        double side = eye.pattern.width;
        Warp warp = eye.warp();
        P[] at = {warp.apply(0, 0), warp.apply(side, 0), warp.apply(side, side), warp.apply(0, side)};
        double ux = (at[1].x - at[0].x + at[2].x - at[3].x) / 4;
        double uy = (at[1].y - at[0].y + at[2].y - at[3].y) / 4;
        double vx = (at[3].x - at[0].x + at[2].x - at[1].x) / 4;
        double vy = (at[3].y - at[0].y + at[2].y - at[1].y) / 4;
        double x = (at[0].x + at[1].x + at[2].x + at[3].x) / 4;
        double y = (at[0].y + at[1].y + at[2].y + at[3].y) / 4;
        return Warp.between(square(0, side / 2), new P[]{new P(x - ux - vx, y - uy - vy), new P(x + ux - vx, y + uy - vy),
                new P(x + ux + vx, y + uy + vy), new P(x - ux + vx, y - uy + vy)});
    }

    /** The grid of the whole {@code symbol}, grown from its bullseye. */
    private static Warp grown(GrayU8 gray, GridPattern pattern, GridFit eye, Symbol symbol, double module) {
        GrayU8 around = new GrayU8(gray.width, gray.height);
        BoxMean.mean(gray, around, Math.max(2, (int) Math.round(WINDOW * module)));
        double middle = pattern.width / 2.0;
        double reach = eye.pattern.width / 2.0;
        Warp flat = parallelogram(eye);
        P[] at = square(0, reach);
        for (int i = 0; i < 4; i++) {
            at[i] = flat.apply(at[i].x, at[i].y);
        }
        Warp warp = Warp.between(square(middle, reach), AztecDetector.rotatedCorners(at, symbol.turns(), symbol.mirror()));
        while (reach < middle) {
            reach = Math.min(middle, reach * GROWTH);
            P[] modules = square(middle, reach);
            P[] corners = new P[4];
            for (int i = 0; i < 4; i++) {
                corners[i] = warp.apply(modules[i].x, modules[i].y);
            }
            climb(gray, around, pattern, modules, corners, reach, module);
            warp = Warp.between(modules, corners);
        }
        return warp;
    }

    /** Moves {@code corners}, one after another, while that makes the modules between them stand out more. */
    private static void climb(GrayU8 gray, GrayU8 around, GridPattern pattern, P[] modules, P[] corners, double reach, double module) {
        double best = contrast(gray, around, pattern, Warp.between(modules, corners), reach);
        for (double step = 0.6 * module; step >= 0.04 * module; step /= 2) {
            boolean moved = true;
            for (int round = 0; moved && round < 10; round++) {
                moved = false;
                for (P corner : corners) {
                    for (int way = 0; way < 4; way++) {
                        double x = corner.x;
                        double y = corner.y;
                        corner.x += way == 0 ? step : way == 1 ? -step : 0;
                        corner.y += way == 2 ? step : way == 3 ? -step : 0;
                        double here = contrast(gray, around, pattern, Warp.between(modules, corners), reach);
                        if (here > best + 1e-6) {
                            best = here;
                            moved = true;
                        } else {
                            corner.x = x;
                            corner.y = y;
                        }
                    }
                }
            }
        }
    }

    /** How much darker or lighter the middles of the modules out to {@code reach} are than the gray around them, in the mean, those known the right way. */
    private static double contrast(GrayU8 gray, GrayU8 around, GridPattern pattern, Warp warp, double reach) {
        if (!warp.valid()) {
            return -1;
        }
        int from = (int) Math.max(0, Math.round(pattern.width / 2.0 - reach));
        int to = pattern.width - from;
        double sum = 0;
        for (int y = from; y < to; y++) {
            for (int x = from; x < to; x++) {
                P at = warp.apply(x + 0.5, y + 0.5);
                double dark = GridPattern.gray(around, at.x, at.y) - GridPattern.gray(gray, at.x, at.y);
                int known = pattern.known[y + QUIET][x + QUIET];
                sum += known == 0 ? Math.abs(dark) : known * dark;
            }
        }
        return sum / ((to - from) * (to - from));
    }
}
