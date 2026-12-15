/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * With findAll a read stops once everything the locators found is read, and a Data Matrix shows them no
 * sign: beside an EAN-13 or a Code 128 already read, a blurred or faint one was no longer looked for.
 * The photo sets hold few such symbols with a label, so a change to the stop rule that loses them
 * shows there as nothing. These frames hold a sharp linear symbol and, beside it, a small matrix symbol
 * turned, blurred, faint, in falling light and in noise, some past reading.
 *
 * <p>The least a mode has to read is pinned a little below what it reads, as a symbol at the edge of
 * reading may go either way with any change; the linear symbol has to read on every frame. The frames are
 * made with {@link StrictMath} and whole-number noise, so they are the same on every JDK.
 */
class FindAllBesideTest {
    private static final int WIDTH = 720;
    private static final int HEIGHT = 480;

    @Test
    void fastModeReadsADataMatrixBesideALinearSymbol() {
        assertReads(BarcodeType.DATA_MATRIX, ReadOptions.fast(), 120, 64);
    }

    @Test
    void aggressiveModeReadsADataMatrixBesideALinearSymbol() {
        assertReads(BarcodeType.DATA_MATRIX, ReadOptions.aggressive(), 60, 29);
    }

    @Test
    void fastModeReadsAQrCodeBesideALinearSymbol() {
        assertReads(BarcodeType.QR_CODE, ReadOptions.fast(), 60, 34);
    }

    @Test
    void fastModeReadsAnAztecCodeBesideALinearSymbol() {
        assertReads(BarcodeType.AZTEC, ReadOptions.fast(), 60, 28);
    }

    private static void assertReads(BarcodeType type, ReadOptions mode, int frames, int least) {
        int read = read(type, mode, frames);
        assertTrue(read >= least, read + " of " + frames + " " + type + " read in " + mode.mode() + " mode, at least " + least + " expected");
    }

    /** On how many of the first {@code frames} frames of {@code type} findAll reads the matrix symbol. */
    static int read(BarcodeType type, ReadOptions mode, int frames) {
        ReadOptions all = mode.findAll(true).timeBudgetMillis(Long.MAX_VALUE);
        return (int) IntStream.range(0, frames).parallel().filter(seed -> {
            String text = "ITEM-" + (70000 + seed);
            List<BarcodeHit> hits = BarcodeReader.sequential().read(frame(seed, type, text), WIDTH, HEIGHT, all);
            assertTrue(hits.stream().anyMatch(hit -> Set.of(Symbology.EAN_13, Symbology.CODE_128).contains(hit.symbology())),
                    "the linear symbol of frame " + seed + " beside " + type + ": " + hits);
            return hits.stream().anyMatch(hit -> hit.text().equals(text));
        }).count();
    }

    /** Frame {@code seed}: a sharp linear symbol at the top left, and {@code text} as a degraded {@code type} at the right. */
    static byte[] frame(int seed, BarcodeType type, String text) {
        Random random = new Random(7919L * seed + type.name().length());
        double paper = 190 + random.nextInt(60);
        double[] light = new double[WIDTH * HEIGHT];
        java.util.Arrays.fill(light, paper);

        Barcode linear = random.nextBoolean() ? BarcodeWriter.encode(BarcodeType.EAN_13, "5901234123457")
                : BarcodeWriter.encode(BarcodeType.CODE_128, "PKG-" + (100000 + seed));
        int top = 30 + random.nextInt(40);
        for (int y = 0; y < 110; y++) {
            for (int x = 0; x < linear.width() * 2; x++) {
                if (linear.isDark(x / 2, 0)) {
                    light[(top + y) * WIDTH + 24 + x] = 20;
                }
            }
        }

        Barcode symbol = BarcodeWriter.encode(type, text);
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
