/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.eval;

import io.github.kamilkrzywanski.barleader.Barcode;
import io.github.kamilkrzywanski.barleader.BarcodeType;
import io.github.kamilkrzywanski.barleader.BarcodeWriter;
import io.github.kamilkrzywanski.barleader.WriteOptions;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * A synthetic photo of one matrix symbol, with modules of 2.5 to 6.5 pixels: turned and seen at an angle, a third of
 * them on bent paper, half with spread or thin ink, a third out of focus and a third shaken, in uneven light and in
 * noise, some past reading. The photo sets hold a few dozen symbols like these, most with a label that gives them as
 * unreadable, so a change that loses them hardly shows there. {@code DegradedSymbolTest} pins how many fast mode reads,
 * and {@link Snapshot} prints every read of them.
 *
 * <p>As the frames of {@link BesideFrame} they are made with {@link StrictMath} and without Java 2D, so they are the same
 * on every JDK and nothing of them is kept in a file.
 *
 * @param type the symbol
 * @param seed what the photo is made from, 0 for the first of its type
 */
public record DegradedSymbol(BarcodeType type, int seed) {
    private static final String FOLDER = "-degraded/";
    private static final String CHARACTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 /:.-abcdefgh";
    private static final int LONGEST = 60;

    /** The photo, {@code side} pixels each way, a byte a pixel. */
    public record Photo(byte[] luminance, int side) {
    }

    /** The photos of every type: 400 of an Aztec Code and 400 of a Data Matrix. */
    public static List<DegradedSymbol> all() {
        List<DegradedSymbol> symbols = new ArrayList<>(of(BarcodeType.AZTEC, 400));
        symbols.addAll(of(BarcodeType.DATA_MATRIX, 400));
        return symbols;
    }

    /** The first {@code count} photos of {@code type}. */
    public static List<DegradedSymbol> of(BarcodeType type, int count) {
        List<DegradedSymbol> symbols = new ArrayList<>(count);
        for (int seed = 0; seed < count; seed++) {
            symbols.add(new DegradedSymbol(type, seed));
        }
        return symbols;
    }

    /** The path a snapshot prints for the photo, {@code synthetic/aztec-degraded/007}. */
    String path() {
        return BesideFrame.ROOT + type.name().toLowerCase(Locale.ROOT).replace('_', '-') + FOLDER + String.format(Locale.ROOT, "%03d", seed);
    }

    /** Whether {@code path} is the {@link #path()} of such a photo. */
    static boolean is(String path) {
        return path.startsWith(BesideFrame.ROOT) && path.contains(FOLDER);
    }

    /** The photo of a {@link #path()}. */
    static DegradedSymbol at(String path) {
        int folder = path.indexOf(FOLDER);
        String type = path.substring(BesideFrame.ROOT.length(), folder).replace('-', '_').toUpperCase(Locale.ROOT);
        return new DegradedSymbol(BarcodeType.valueOf(type), Integer.parseInt(path.substring(folder + FOLDER.length())));
    }

    private Random random() {
        return new Random(15485863L * seed + 3);
    }

    /** The text of the symbol. */
    public String text() {
        return text(random());
    }

    private static String text(Random random) {
        int length = 10 + random.nextInt(110);
        StringBuilder text = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            text.append(CHARACTERS.charAt(random.nextInt(CHARACTERS.length())));
        }
        return text.substring(0, Math.min(LONGEST, length));
    }

    BufferedImage image() {
        Photo photo = photo();
        BufferedImage image = new BufferedImage(photo.side, photo.side, BufferedImage.TYPE_BYTE_GRAY);
        image.getRaster().setDataElements(0, 0, photo.side, photo.side, photo.luminance);
        return image;
    }

    public Photo photo() {
        Random random = random();
        Barcode code = BarcodeWriter.encode(type, text(random), WriteOptions.defaults().quietZone(0));
        double module = 2.5 + random.nextDouble() * 4;
        int side = (int) (StrictMath.hypot(code.width(), code.height()) * module * 1.15 + 60);
        double turn = random.nextDouble() * 360 * Math.PI / 180;
        double slantX = (random.nextDouble() - 0.5) * 0.3 / (code.width() * module);
        double slantY = (random.nextDouble() - 0.5) * 0.3 / (code.width() * module);
        double bend = random.nextInt(3) == 0 ? random.nextDouble() * 1.5 : 0;
        double spread = random.nextInt(2) == 0 ? (random.nextDouble() - 0.3) * 0.6 : 0;
        double ink = 20 + random.nextInt(60);
        double paper = 130 + random.nextInt(110);
        double fallX = (random.nextDouble() - 0.5) * 80 / side;
        double fallY = (random.nextDouble() - 0.5) * 80 / side;
        double cos = StrictMath.cos(turn);
        double sin = StrictMath.sin(turn);
        double middle = side / 2.0;
        double[] light = new double[side * side];
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                double sum = 0;
                for (int part = 0; part < 9; part++) {
                    double dx = x + (part % 3 + 0.5) / 3 - middle;
                    double dy = y + (part / 3 + 0.5) / 3 - middle;
                    double depth = 1 + slantX * dx + slantY * dy;
                    double u = (cos * dx + sin * dy) / depth / module + code.width() / 2.0;
                    double v = (-sin * dx + cos * dy) / depth / module + code.height() / 2.0;
                    v += bend * StrictMath.sin(Math.PI * u / code.width());
                    sum += inked(code, u, (int) StrictMath.floor(v), spread) ? ink : paper;
                }
                light[y * side + x] = sum / 9 + fallX * (x - middle) + fallY * (y - middle);
            }
        }
        int blur = random.nextInt(3);
        if (blur == 1) {
            light = spread(light, side, disc((0.3 + random.nextDouble() * 0.9) * module));
        } else if (blur == 2) {
            double length = (0.5 + random.nextDouble() * 1.2) * module;
            light = spread(light, side, line(length, random.nextDouble() * Math.PI));
        }
        double noise = random.nextDouble() * 6;
        byte[] luminance = new byte[side * side];
        for (int i = 0; i < luminance.length; i++) {
            luminance[i] = (byte) (int) Math.max(0, Math.min(255, light[i] + noise * random.nextGaussian()));
        }
        return new Photo(luminance, side);
    }

    /** Whether row {@code row} is dark at {@code u}, where the ink of a dark module spreads by {@code spread} modules to both sides, or falls short by it. */
    private static boolean inked(Barcode code, double u, int row, double spread) {
        if (row < 0 || row >= code.height()) {
            return false;
        }
        boolean here = dark(code, u, row);
        boolean left = dark(code, u - Math.abs(spread), row);
        boolean right = dark(code, u + Math.abs(spread), row);
        return spread >= 0 ? here || left || right : here && left && right;
    }

    private static boolean dark(Barcode code, double u, int row) {
        int column = (int) StrictMath.floor(u);
        return column >= 0 && column < code.width() && code.isDark(column, row);
    }

    /** A point of light out of focus, over {@code radius} pixels each way: the offset across and down and the share of each pixel. */
    private static List<double[]> disc(double radius) {
        List<double[]> points = new ArrayList<>();
        int reach = (int) StrictMath.ceil(radius);
        for (int y = -reach; y <= reach; y++) {
            for (int x = -reach; x <= reach; x++) {
                add(points, x, y, Math.min(1, radius + 0.5 - StrictMath.hypot(x, y)));
            }
        }
        return points;
    }

    /** A point of light shaken over {@code length} pixels at {@code angle}. */
    private static List<double[]> line(double length, double angle) {
        List<double[]> points = new ArrayList<>();
        int reach = (int) StrictMath.ceil(length / 2);
        double cos = StrictMath.cos(angle);
        double sin = StrictMath.sin(angle);
        for (int y = -reach; y <= reach; y++) {
            for (int x = -reach; x <= reach; x++) {
                if (Math.abs(x * cos + y * sin) <= length / 2) {
                    add(points, x, y, 1 - Math.abs(y * cos - x * sin));
                }
            }
        }
        return points;
    }

    private static void add(List<double[]> points, int x, int y, double share) {
        if (share > 0) {
            points.add(new double[]{x, y, share});
        }
    }

    /** {@code light} with every point spread as {@code points}; past the edge lies what is at it. */
    private static double[] spread(double[] light, int side, List<double[]> points) {
        double total = 0;
        for (double[] point : points) {
            total += point[2];
        }
        double[] out = new double[light.length];
        for (double[] point : points) {
            int dx = (int) point[0];
            int dy = (int) point[1];
            for (int y = 0; y < side; y++) {
                int from = Math.max(0, Math.min(side - 1, y + dy)) * side;
                for (int x = 0; x < side; x++) {
                    out[y * side + x] += point[2] * light[from + Math.max(0, Math.min(side - 1, x + dx))];
                }
            }
        }
        for (int i = 0; i < out.length; i++) {
            out[i] /= total;
        }
        return out;
    }
}
