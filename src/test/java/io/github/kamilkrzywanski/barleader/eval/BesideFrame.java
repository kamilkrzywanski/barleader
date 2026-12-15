/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.eval;

import io.github.kamilkrzywanski.barleader.Barcode;
import io.github.kamilkrzywanski.barleader.BarcodeType;
import io.github.kamilkrzywanski.barleader.BarcodeWriter;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * A synthetic frame with two symbols: a sharp EAN-13 or Code 128 at the top left and, at the right, a
 * small matrix symbol turned, blurred, faint, in falling light and in noise, on some frames past reading.
 * The photo sets hold few such pairs with a label, so a change that loses the second symbol shows there
 * as nothing. {@code FindAllBesideTest} pins how many of them findAll reads, and {@link Snapshot} prints
 * every read of them.
 *
 * <p>The frames are made with {@link StrictMath} and whole-number noise and without Java 2D, so they are
 * the same on every JDK and nothing of them is kept in a file.
 *
 * @param type the matrix symbol
 * @param seed what the frame is made from, 0 for the first of its type
 */
public record BesideFrame(BarcodeType type, int seed) {
    public static final int WIDTH = 720;
    public static final int HEIGHT = 480;
    /** What the paths of the frames begin with in a snapshot, as if they lay in a folder. */
    static final String ROOT = "synthetic/";
    private static final String FOLDER = "-beside-linear/";

    /** The frames of every type: 120 with a Data Matrix, of which the locators see no sign, 60 with a QR code and 60 with an Aztec code. */
    public static List<BesideFrame> all() {
        List<BesideFrame> frames = new ArrayList<>(of(BarcodeType.DATA_MATRIX, 120));
        frames.addAll(of(BarcodeType.QR_CODE, 60));
        frames.addAll(of(BarcodeType.AZTEC, 60));
        return frames;
    }

    /** The first {@code count} frames of {@code type}. */
    public static List<BesideFrame> of(BarcodeType type, int count) {
        List<BesideFrame> frames = new ArrayList<>(count);
        for (int seed = 0; seed < count; seed++) {
            frames.add(new BesideFrame(type, seed));
        }
        return frames;
    }

    /** The path a snapshot prints for the frame, {@code synthetic/data-matrix-beside-linear/007}. */
    String path() {
        return ROOT + type.name().toLowerCase(Locale.ROOT).replace('_', '-') + FOLDER + String.format(Locale.ROOT, "%03d", seed);
    }

    /** The frame of a {@link #path()}. */
    static BesideFrame at(String path) {
        int folder = path.indexOf(FOLDER);
        String type = path.substring(ROOT.length(), folder).replace('-', '_').toUpperCase(Locale.ROOT);
        return new BesideFrame(BarcodeType.valueOf(type), Integer.parseInt(path.substring(folder + FOLDER.length())));
    }

    /** The text of the matrix symbol. */
    public String text() {
        return "ITEM-" + (70000 + seed);
    }

    /** The type of the linear symbol, {@code EAN_13} or {@code CODE_128}. */
    BarcodeType linearType() {
        Random random = random();
        paper(random);
        return linearType(random);
    }

    /** The text of the linear symbol. */
    public String linearText() {
        return linearText(linearType());
    }

    private Random random() {
        return new Random(7919L * seed + type.name().length());
    }

    private static double paper(Random random) {
        return 190 + random.nextInt(60);
    }

    private static BarcodeType linearType(Random random) {
        return random.nextBoolean() ? BarcodeType.EAN_13 : BarcodeType.CODE_128;
    }

    private String linearText(BarcodeType linearType) {
        return linearType == BarcodeType.EAN_13 ? "5901234123457" : "PKG-" + (100000 + seed);
    }

    BufferedImage image() {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_BYTE_GRAY);
        image.getRaster().setDataElements(0, 0, WIDTH, HEIGHT, luminance());
        return image;
    }

    /** The frame, {@link #WIDTH} by {@link #HEIGHT}, a byte a pixel. */
    public byte[] luminance() {
        Random random = random();
        double paper = paper(random);
        double[] light = new double[WIDTH * HEIGHT];
        Arrays.fill(light, paper);

        BarcodeType linearType = linearType(random);
        Barcode linear = BarcodeWriter.encode(linearType, linearText(linearType));
        int top = 30 + random.nextInt(40);
        for (int y = 0; y < 110; y++) {
            for (int x = 0; x < linear.width() * 2; x++) {
                if (linear.isDark(x / 2, 0)) {
                    light[(top + y) * WIDTH + 24 + x] = 20;
                }
            }
        }

        Barcode symbol = BarcodeWriter.encode(type, text());
        double module = 2 + random.nextInt(4);
        double ink = paper - 40 - random.nextInt(140);
        double turn = random.nextInt(4) == 0 ? 0 : StrictMath.toRadians(random.nextInt(90));
        double cos = StrictMath.cos(turn) / module;
        double sin = StrictMath.sin(turn) / module;
        double shear = random.nextInt(21) / 100.0 - 0.1;
        int left = WIDTH / 2 + 10;
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = left; x < WIDTH; x++) {
                int dark = 0;
                for (int part = 0; part < 9; part++) {
                    double dx = x + (part % 3 * 2 + 1) / 6.0 - 0.75 * WIDTH;
                    double dy = y + (part / 3 * 2 + 1) / 6.0 - 0.58 * HEIGHT;
                    double v = dy * cos - dx * sin;
                    int column = (int) StrictMath.floor(dx * cos + dy * sin + shear * v + symbol.width() / 2.0);
                    int row = (int) StrictMath.floor(v + symbol.height() / 2.0);
                    if (column >= 0 && row >= 0 && column < symbol.width() && row < symbol.height() && symbol.isDark(column, row)) {
                        dark++;
                    }
                }
                light[y * WIDTH + x] += (Math.max(0, ink) - paper) * dark / 9;
            }
        }
        double[] blurred = blur(light, left, module * random.nextInt(63) / 100.0);

        int noise = random.nextInt(21);
        double fall = random.nextInt(50) / 100.0;
        byte[] luminance = new byte[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                double value = blurred[y * WIDTH + x] * (1 - fall * x / WIDTH) + random.nextInt(2 * noise + 1) - noise;
                luminance[y * WIDTH + x] = (byte) Math.max(0, Math.min(255, (int) StrictMath.floor(value + 0.5)));
            }
        }
        return luminance;
    }

    /** {@code light} with the columns from {@code left} on blurred by a Gaussian of {@code sigma} pixels. */
    private static double[] blur(double[] light, int left, double sigma) {
        if (sigma < 0.2) {
            return light;
        }
        int reach = (int) StrictMath.ceil(3 * sigma);
        double[] weights = new double[2 * reach + 1];
        double sum = 0;
        for (int i = -reach; i <= reach; i++) {
            weights[i + reach] = StrictMath.exp(-i * i / (2 * sigma * sigma));
            sum += weights[i + reach];
        }
        double[] rows = light.clone();
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = left; x < WIDTH; x++) {
                double value = 0;
                for (int i = -reach; i <= reach; i++) {
                    value += weights[i + reach] * light[y * WIDTH + Math.max(left, Math.min(WIDTH - 1, x + i))];
                }
                rows[y * WIDTH + x] = value / sum;
            }
        }
        double[] out = rows.clone();
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = left; x < WIDTH; x++) {
                double value = 0;
                for (int i = -reach; i <= reach; i++) {
                    value += weights[i + reach] * rows[Math.max(0, Math.min(HEIGHT - 1, y + i)) * WIDTH + x];
                }
                out[y * WIDTH + x] = value / sum;
            }
        }
        return out;
    }
}
