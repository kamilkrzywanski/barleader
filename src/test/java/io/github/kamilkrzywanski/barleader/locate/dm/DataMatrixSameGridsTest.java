/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.image.BinaryBitmap;
import io.github.kamilkrzywanski.barleader.image.BlackMatrix;
import io.github.kamilkrzywanski.barleader.image.GrayImages;
import io.github.kamilkrzywanski.barleader.image.GrayLuminanceSource;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.locate.dm.DataMatrixDetector.Grid;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Bits;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.P;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The edge walk that reads the array directly and the history kept per thread trace every point
 * {@link ReferenceDataMatrixDetector}, the detector before them, traced: the same pure grid, the
 * same grids of the edge trace, corner for corner to the bit and module for module, and the same
 * symbols, in both polarities.
 */
class DataMatrixSameGridsTest {
    private static final Method DETECT_NEW;
    private static final Method DETECT_PURE;

    static {
        try {
            DETECT_NEW = DataMatrixDetector.class.getDeclaredMethod("detectNew", Bits.class, boolean.class, boolean.class, List.class);
            DETECT_NEW.setAccessible(true);
            DETECT_PURE = DataMatrixDetector.class.getDeclaredMethod("detectPure", Bits.class);
            DETECT_PURE.setAccessible(true);
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @Test
    void officialSamples() throws IOException {
        List<Path> images;
        try (Stream<Path> files = Files.walk(Path.of("src/test/resources/official"))) {
            images = files.filter(p -> p.getParent().getFileName().toString().startsWith("datamatrix"))
                    .filter(p -> p.toString().matches(".*\\.(png|jpe?g)$")).sorted().toList();
        }
        assertTrue(images.size() > 20, "official Data Matrix samples: " + images.size());
        int symbols = 0;
        for (Path path : images) {
            BufferedImage image = ImageIO.read(path.toFile());
            GrayU8 gray = GrayImages.from(image);
            symbols += same(DmBinarizer.blackMatrix(gray), path + " dm");
            BlackMatrix hybrid = BinaryBitmap.hybrid(new GrayLuminanceSource(gray)).getBlackMatrix();
            if (hybrid != null && hybrid.width() >= 3 && hybrid.height() >= 3) {
                symbols += same(Bits.of(hybrid), path + " hybrid");
            }
        }
        assertTrue(symbols > 20, "symbols read: " + symbols);
    }

    @Test
    void randomMatrices() {
        Random random = new Random(23);
        for (int k = 0; k < 300; k++) {
            int width = 1 + random.nextInt(k % 5 == 0 ? 6 : 260);
            int height = 1 + random.nextInt(k % 7 == 0 ? 6 : 260);
            Bits bits = new Bits(width, height);
            int block = 1 + random.nextInt(6);
            double density = random.nextDouble();
            for (int y = 0; y < height; y += block) {
                for (int x = 0; x < width; x += block) {
                    boolean black = random.nextDouble() < density;
                    for (int yy = y; yy < Math.min(height, y + block); yy++) {
                        for (int xx = x; xx < Math.min(width, x + block); xx++) {
                            if (black) {
                                bits.set(xx, yy);
                            }
                        }
                    }
                }
            }
            same(bits, "random " + k);
        }
    }

    @Test
    void longRunsAndEdgesEitherSideOfWordBoundaries() {
        for (int width : new int[]{63, 64, 65, 127, 128, 129, 257}) {
            Bits bits = new Bits(width, 89);
            for (int y = 0; y < bits.height; y++) {
                for (int x = 0; x < width; x++) {
                    if (y % 29 == 0 || (y > 5 && y < 78 && (x % 64 < 2 || x % 64 == 63))) {
                        bits.set(x, y);
                    }
                }
            }
            same(bits, "runs " + width);
        }
    }

    @Test
    void synthesizedSymbolsAtAnglesAndScales() {
        Random random = new Random(29);
        int symbols = 0;
        for (int k = 0; k < 40; k++) {
            com.google.zxing.common.BitMatrix symbol = new com.google.zxing.datamatrix.DataMatrixWriter().encode(
                    "DM-" + k + "-" + random.nextInt(1_000_000), com.google.zxing.BarcodeFormat.DATA_MATRIX, 0, 0);
            double module = 2 + random.nextDouble() * 5;
            double angle = Math.toRadians(random.nextInt(360));
            GrayU8 gray = render(symbol, module, angle, random);
            Bits bits = DmBinarizer.blackMatrix(gray);
            symbols += same(bits, "symbol " + k);
        }
        assertTrue(symbols > 20, "symbols read: " + symbols);
    }

    /** The symbol turned by {@code angle}, {@code module} pixels a module, on a noisy light page. */
    private static GrayU8 render(com.google.zxing.common.BitMatrix symbol, double module, double angle, Random random) {
        int side = (int) Math.ceil((Math.max(symbol.getWidth(), symbol.getHeight()) + 8) * module * 1.5);
        GrayU8 gray = new GrayU8(side, side);
        double cos = Math.cos(angle), sin = Math.sin(angle);
        double centre = side / 2.0;
        for (int y = 0; y < side; y++) {
            for (int x = 0; x < side; x++) {
                double u = ((x - centre) * cos + (y - centre) * sin) / module + symbol.getWidth() / 2.0;
                double v = (-(x - centre) * sin + (y - centre) * cos) / module + symbol.getHeight() / 2.0;
                int mx = (int) Math.floor(u), my = (int) Math.floor(v);
                boolean black = mx >= 0 && my >= 0 && mx < symbol.getWidth() && my < symbol.getHeight() && symbol.get(mx, my);
                gray.set(x, y, (black ? 30 : 220) + random.nextInt(20));
            }
        }
        return gray;
    }

    /** Both detectors on {@code bits} and on its inverse; the symbols read. */
    private static int same(Bits bits, String what) {
        int symbols = 0;
        Bits flipped = bits.copy();
        flipped.flipAll();
        for (Bits b : new Bits[]{bits, flipped}) {
            String where = what + (b == bits ? " normal" : " inverted");
            assertEquals(grid(ReferenceDataMatrixDetector.detectPure(b)), grid(invoke(DETECT_PURE, b)), "detectPure " + where);
            List<Grid> expected = new ArrayList<>();
            ReferenceDataMatrixDetector.detectNew(b, true, true, expected);
            List<Grid> actual = new ArrayList<>();
            invokeNew(b, actual);
            assertEquals(grids(expected), grids(actual), "detectNew " + where);
            List<DataMatrixDetector.Found> reference = ReferenceDataMatrixDetector.read(b);
            assertEquals(found(reference), found(DataMatrixDetector.read(b)), "read " + where);
            symbols += reference.size();
        }
        return symbols;
    }

    private static Grid invoke(Method method, Bits bits) {
        try {
            return (Grid) method.invoke(null, bits);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void invokeNew(Bits bits, List<Grid> out) {
        try {
            DETECT_NEW.invoke(null, bits, true, true, out);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String grids(List<Grid> grids) {
        StringBuilder s = new StringBuilder();
        for (Grid grid : grids) {
            s.append(grid(grid)).append('\n');
        }
        return s.toString();
    }

    /** The corners to the bit and every module of a grid. */
    private static String grid(Grid grid) {
        if (grid == null) {
            return "none";
        }
        StringBuilder s = new StringBuilder();
        for (P corner : grid.corners()) {
            s.append(Double.doubleToRawLongBits(corner.x)).append(',').append(Double.doubleToRawLongBits(corner.y)).append(' ');
        }
        s.append(grid.bits().width).append('x').append(grid.bits().height).append(' ');
        for (int y = 0; y < grid.bits().height; y++) {
            for (int x = 0; x < grid.bits().width; x++) {
                s.append(grid.bits().get(x, y) ? '1' : '0');
            }
        }
        return s.toString();
    }

    private static String found(List<DataMatrixDetector.Found> symbols) {
        StringBuilder s = new StringBuilder();
        for (DataMatrixDetector.Found f : symbols) {
            s.append(f.text()).append('|').append(Arrays.toString(f.bytes())).append('|').append(f.orientationDegrees());
            for (var corner : f.corners()) {
                s.append('|').append(Double.doubleToRawLongBits(corner.x())).append(',').append(Double.doubleToRawLongBits(corner.y()));
            }
            s.append('\n');
        }
        return s.toString();
    }
}
