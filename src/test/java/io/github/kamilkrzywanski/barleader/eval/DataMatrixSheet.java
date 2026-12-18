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
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * A synthetic scan of an A4 sheet at 200 DPI in gray, 1654×2339 pixels, that carries two to five Data Matrix symbols
 * with modules of 2.2 to 5 pixels: most of them about level with the slight skew of the page, three in ten turned any
 * way, three in ten faint, of ink 25 to 60 levels darker than the paper, and now and then one that runs off the edge
 * of the page by up to half a module. Two pages in three carry lines of print in the cells beside the symbols, the
 * third is a sheet of labels with nothing else. The scanner blurs the page a little and adds noise.
 *
 * <p>Such pages are what issue 71 read: with {@code findAll} a read ends once everything the locators found is
 * read, and a Data Matrix shows them no sign, so the steps that read a faint one did not run. The photo sets hold
 * no such pages. {@code DataMatrixSheetTest} reads the pages on which only those steps read a symbol, and {@link Snapshot}
 * prints every read of all of them.
 *
 * <p>As the frames of {@link BesideFrame} they are made with {@link StrictMath} and without Java 2D, so they are the
 * same on every JDK and nothing of them is kept in a file.
 *
 * @param seed what the page is made from, 0 for the first
 */
public record DataMatrixSheet(int seed) {
    private static final String FOLDER = "data-matrix-sheet/";
    private static final String CHARACTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 /:.-abcdefgh";
    /** A4 at 200 DPI. */
    static final int WIDTH = 1654;
    static final int HEIGHT = 2339;
    private static final int COLUMNS = 3;
    private static final int ROWS = 4;

    /** The page, a byte a pixel, with the texts of its symbols. */
    public record Page(byte[] luminance, int width, int height, List<String> texts) {
    }

    /** The 160 pages. */
    public static List<DataMatrixSheet> all() {
        return first(160);
    }

    /** The first {@code count} pages. */
    public static List<DataMatrixSheet> first(int count) {
        List<DataMatrixSheet> pages = new ArrayList<>(count);
        for (int seed = 0; seed < count; seed++) {
            pages.add(new DataMatrixSheet(seed));
        }
        return pages;
    }

    /** The path a snapshot prints for the page, {@code synthetic/data-matrix-sheet/007}. */
    String path() {
        return BesideFrame.ROOT + FOLDER + String.format(Locale.ROOT, "%03d", seed);
    }

    /** Whether {@code path} is the {@link #path()} of such a page. */
    static boolean is(String path) {
        return path.startsWith(BesideFrame.ROOT + FOLDER);
    }

    /** The page of a {@link #path()}. */
    static DataMatrixSheet at(String path) {
        return new DataMatrixSheet(Integer.parseInt(path.substring((BesideFrame.ROOT + FOLDER).length())));
    }

    BufferedImage image() {
        Page page = page();
        BufferedImage image = new BufferedImage(page.width, page.height, BufferedImage.TYPE_BYTE_GRAY);
        image.getRaster().setDataElements(0, 0, page.width, page.height, page.luminance);
        return image;
    }

    /** The texts of the symbols on the page. */
    public List<String> texts() {
        List<String> texts = new ArrayList<>();
        for (Symbol symbol : layout(new Random(32452843L * seed + 7)).symbols) {
            texts.add(symbol.text);
        }
        return texts;
    }

    /** A symbol of the page: its middle, size of a module, turn and ink. */
    private record Symbol(String text, Barcode code, double x, double y, double module, double turn, double ink) {
    }

    /** What the page holds, drawn from {@code random} before any pixel: the paper, its fall of light, whether print fills the free cells, and the symbols. */
    private record Layout(double paper, double fallX, double fallY, boolean print, List<Integer> used, List<Symbol> symbols) {
    }

    private static Layout layout(Random random) {
        double paper = 205 + random.nextInt(40);
        double fallX = (random.nextDouble() - 0.5) * 30 / WIDTH;
        double fallY = (random.nextDouble() - 0.5) * 30 / HEIGHT;
        double skew = (random.nextDouble() - 0.5) * 3 * Math.PI / 180;
        boolean print = random.nextInt(3) != 0;
        int cellWidth = WIDTH / COLUMNS;
        int cellHeight = HEIGHT / ROWS;
        List<Integer> cells = new ArrayList<>();
        for (int i = 0; i < COLUMNS * ROWS; i++) {
            cells.add(i);
        }
        Collections.shuffle(cells, random);
        List<Integer> used = List.copyOf(cells.subList(0, 2 + random.nextInt(4)));
        List<Symbol> symbols = new ArrayList<>();
        for (int cell : used) {
            int column = cell % COLUMNS;
            int row = cell / COLUMNS;
            String text = text(random);
            Barcode code = BarcodeWriter.encode(BarcodeType.DATA_MATRIX, text, WriteOptions.defaults().quietZone(0));
            double module = 2.2 + random.nextDouble() * 2.8;
            boolean turned = random.nextInt(10) < 3;
            double turn = turned ? random.nextDouble() * 2 * Math.PI : skew + (random.nextDouble() - 0.5) * 4 * Math.PI / 180;
            boolean faint = random.nextInt(10) < 3;
            double ink = faint ? paper - 25 - random.nextInt(35) : 20 + random.nextInt(50);
            double reach = StrictMath.hypot(code.width(), code.height()) * module / 2;
            double x = column * cellWidth + reach + 20 + random.nextDouble() * Math.max(1, cellWidth - 2 * reach - 40);
            double y = row * cellHeight + reach + 20 + random.nextDouble() * Math.max(1, cellHeight - 2 * reach - 40);
            // A level symbol in a cell at the edge of the page may run off it by up to half a module.
            if (random.nextInt(8) == 0 && !turned) {
                double half = Math.max(code.width(), code.height()) * module / 2;
                double over = random.nextDouble() * 0.5 * module;
                if (column == 0) {
                    x = half - over;
                } else if (column == COLUMNS - 1) {
                    x = WIDTH - half + over;
                } else if (row == 0) {
                    y = half - over;
                } else if (row == ROWS - 1) {
                    y = HEIGHT - half + over;
                }
            }
            symbols.add(new Symbol(text, code, x, y, module, turn, ink));
        }
        return new Layout(paper, fallX, fallY, print, used, symbols);
    }

    public Page page() {
        Random random = new Random(32452843L * seed + 7);
        Layout layout = layout(random);
        double[] light = new double[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                light[y * WIDTH + x] = layout.paper + layout.fallX * (x - WIDTH / 2.0) + layout.fallY * (y - HEIGHT / 2.0);
            }
        }
        if (layout.print) {
            int cellWidth = WIDTH / COLUMNS;
            int cellHeight = HEIGHT / ROWS;
            for (int cell = 0; cell < COLUMNS * ROWS; cell++) {
                if (!layout.used.contains(cell)) {
                    print(light, random, (cell % COLUMNS) * cellWidth + 40, (cell / COLUMNS) * cellHeight + 40, cellWidth - 80, cellHeight - 80);
                }
            }
        }
        List<String> texts = new ArrayList<>();
        for (Symbol symbol : layout.symbols) {
            draw(light, symbol.code, symbol.x, symbol.y, symbol.module, symbol.turn, symbol.ink);
            texts.add(symbol.text);
        }
        light = blur(light, 0.4 + random.nextDouble() * 0.8);
        double noise = 1 + random.nextDouble() * 3;
        byte[] luminance = new byte[WIDTH * HEIGHT];
        for (int i = 0; i < luminance.length; i++) {
            luminance[i] = (byte) (int) Math.max(0, Math.min(255, StrictMath.rint(light[i] + noise * random.nextGaussian())));
        }
        return new Page(luminance, WIDTH, HEIGHT, List.copyOf(texts));
    }

    private static String text(Random random) {
        int length = 10 + random.nextInt(50);
        StringBuilder text = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            text.append(CHARACTERS.charAt(random.nextInt(CHARACTERS.length())));
        }
        return text.toString();
    }

    /** Lines of print in the box from {@code x0}, {@code y0}: words of letters of two strokes and a bar. */
    private static void print(double[] light, Random random, int x0, int y0, int width, int height) {
        int lineHeight = 22 + random.nextInt(10);
        double ink = 30 + random.nextInt(50);
        for (int y = y0; y + lineHeight < y0 + height; y += lineHeight + 8 + random.nextInt(6)) {
            int x = x0;
            int end = x0 + width - random.nextInt(width / 3);
            while (x < end) {
                int word = 15 + random.nextInt(70);
                for (int letter = x; letter < Math.min(end, x + word); letter += 9 + random.nextInt(3)) {
                    int top = y + (random.nextInt(4) == 0 ? 0 : 6);
                    int bottom = y + lineHeight - (random.nextInt(5) == 0 ? 0 : 6);
                    for (int stroke = 0; stroke < 2; stroke++) {
                        int at = letter + random.nextInt(6);
                        fill(light, at, top + random.nextInt(4), at + 2, bottom, ink);
                    }
                    int bar = top + random.nextInt(Math.max(1, bottom - top));
                    fill(light, letter, bar, letter + 6, bar + 2, ink);
                }
                x += word + 10 + random.nextInt(8);
            }
        }
    }

    private static void fill(double[] light, int x0, int y0, int x1, int y1, double ink) {
        for (int y = Math.max(0, y0); y < Math.min(HEIGHT, y1); y++) {
            for (int x = Math.max(0, x0); x < Math.min(WIDTH, x1); x++) {
                light[y * WIDTH + x] = ink;
            }
        }
    }

    /** {@code code} with its middle at {@code cx}, {@code cy}, turned by {@code turn}, each pixel the share of nine points of it that fall on ink. */
    private static void draw(double[] light, Barcode code, double cx, double cy, double module, double turn, double ink) {
        double cos = StrictMath.cos(turn);
        double sin = StrictMath.sin(turn);
        double reach = StrictMath.hypot(code.width(), code.height()) * module / 2 + 2;
        for (int y = (int) Math.max(0, cy - reach); y < Math.min(HEIGHT, cy + reach); y++) {
            for (int x = (int) Math.max(0, cx - reach); x < Math.min(WIDTH, cx + reach); x++) {
                int dark = 0;
                for (int part = 0; part < 9; part++) {
                    double dx = x + (part % 3 + 0.5) / 3 - cx;
                    double dy = y + (part / 3 + 0.5) / 3 - cy;
                    int column = (int) StrictMath.floor((cos * dx + sin * dy) / module + code.width() / 2.0);
                    int row = (int) StrictMath.floor((-sin * dx + cos * dy) / module + code.height() / 2.0);
                    if (column >= 0 && row >= 0 && column < code.width() && row < code.height() && code.isDark(column, row)) {
                        dark++;
                    }
                }
                if (dark > 0) {
                    double paper = light[y * WIDTH + x];
                    light[y * WIDTH + x] = paper + (ink - paper) * dark / 9.0;
                }
            }
        }
    }

    /** {@code light} through a Gaussian of {@code sigma} pixels, across and then down; past the edge lies what is at it. */
    private static double[] blur(double[] light, double sigma) {
        int reach = (int) StrictMath.ceil(sigma * 3);
        double[] kernel = new double[2 * reach + 1];
        double sum = 0;
        for (int i = -reach; i <= reach; i++) {
            kernel[i + reach] = StrictMath.exp(-i * i / (2 * sigma * sigma));
            sum += kernel[i + reach];
        }
        for (int i = 0; i < kernel.length; i++) {
            kernel[i] /= sum;
        }
        double[] across = new double[light.length];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                double total = 0;
                for (int i = -reach; i <= reach; i++) {
                    total += kernel[i + reach] * light[y * WIDTH + Math.max(0, Math.min(WIDTH - 1, x + i))];
                }
                across[y * WIDTH + x] = total;
            }
        }
        double[] out = new double[light.length];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                double total = 0;
                for (int i = -reach; i <= reach; i++) {
                    total += kernel[i + reach] * across[Math.max(0, Math.min(HEIGHT - 1, y + i)) * WIDTH + x];
                }
                out[y * WIDTH + x] = total;
            }
        }
        return out;
    }
}
