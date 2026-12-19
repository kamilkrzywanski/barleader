/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.eval;

import io.github.kamilkrzywanski.barleader.Barcode;
import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.BarcodeType;
import io.github.kamilkrzywanski.barleader.BarcodeWriter;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.Symbology;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * One read of a large synthetic frame, to see how much heap a read needs: run with {@code -Xmx}, it prints {@code OK}
 * and the texts read, or exits with 3 when the heap runs out. {@code PeakHeapTest} runs each {@link Scenario} in a
 * JVM of its own under a pinned limit; {@code --least <scenario>} finds the least {@code -Xmx}, to 4 MB, at which
 * the read still returns what it returns with 4 GB, in JVMs of its own.
 *
 * <p>The frames are made in the run, the same on every JDK: a page of print on light paper under uneven light with a
 * patch of bars that is no symbol, so the frame shows the signs of one and a read runs every step of its mode without
 * reading anything; and a page of print with a QR code on it, as on a label. A read is given the luminance itself, so
 * the heap holds the frame once.
 *
 * <pre>
 * mvn -q -Ppeak-heap test-compile exec:java -Dexec.args="--least FAST_ALL_PARALLEL_QR"
 * </pre>
 */
public final class PeakHeap {
    static final String TEXT = "https://example.com/peak-heap/0123456789";

    /** What is read, and how. */
    public enum Scenario {
        /** 5440×3648 with a QR code, fast mode with findAll for the matrix formats on {@code parallel()}: the read of issue 72. */
        FAST_ALL_PARALLEL_QR(5440, 3648, true, false, true, true),
        /** 4000×3000 of print, nothing read, fast mode with findAll, one piece at a time. */
        FAST_ALL_SEQUENTIAL_PRINT(4000, 3000, false, false, true, false),
        /** The same on {@code parallel()}. */
        FAST_ALL_PARALLEL_PRINT(4000, 3000, false, false, true, true),
        /** The same in aggressive mode, one piece at a time: Sauvola and the blob search run. */
        AGGRESSIVE_ALL_SEQUENTIAL_PRINT(4000, 3000, false, true, true, false);

        final int width;
        final int height;
        final boolean qr;
        final boolean aggressive;
        final boolean findAll;
        final boolean parallel;

        Scenario(int width, int height, boolean qr, boolean aggressive, boolean findAll, boolean parallel) {
            this.width = width;
            this.height = height;
            this.qr = qr;
            this.aggressive = aggressive;
            this.findAll = findAll;
            this.parallel = parallel;
        }

        /** What a read of the frame returns: the QR code, or nothing. */
        public List<String> expected() {
            return qr ? List.of("QR_CODE|" + TEXT) : List.of();
        }
    }

    private PeakHeap() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 2 && args[0].equals("--least")) {
            System.out.println(least(Scenario.valueOf(args[1])) + " MB");
            return;
        }
        Scenario scenario = Scenario.valueOf(args[0]);
        byte[] frame = frame(scenario);
        try {
            System.out.println("OK " + String.join(" ;; ", read(scenario, frame)));
        } catch (OutOfMemoryError e) {
            System.out.println("OOM");
            System.exit(3);
        }
    }

    static List<String> read(Scenario scenario, byte[] frame) {
        ReadOptions options = (scenario.aggressive ? ReadOptions.aggressive() : ReadOptions.fast())
                .findAll(scenario.findAll).timeBudgetMillis(Long.MAX_VALUE);
        if (scenario.qr) {
            options = options.symbologies(Symbology.QR_CODE, Symbology.MICRO_QR, Symbology.DATA_MATRIX, Symbology.AZTEC, Symbology.PDF_417);
        }
        BarcodeReader reader = scenario.parallel ? BarcodeReader.parallel() : BarcodeReader.sequential();
        List<String> texts = new ArrayList<>();
        for (BarcodeHit hit : reader.read(frame, scenario.width, scenario.height, options)) {
            texts.add(hit.symbology() + "|" + hit.text());
        }
        return texts;
    }

    /** The frame of {@code scenario}, a byte a pixel. */
    static byte[] frame(Scenario scenario) {
        int width = scenario.width;
        int height = scenario.height;
        Random random = new Random(1_000_003L * width + height);
        byte[] frame = new byte[width * height];
        int[] light = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                light[y * width + x] = 175 + 50 * x / width + 20 * y / height;
            }
        }
        // lines of print, words of letters of two strokes and a bar
        if (!scenario.qr) {
            // a comb of even bars, which shows the locators a linear symbol and no reader takes for one: bars of
            // random widths read as a Code 128 of one character
            int x = width / 3;
            int top = height / 2;
            fill(light, width, x - 60, top - 40, x + 1180, top + 400, 230);
            for (int bar = 0; bar < 70; bar++) {
                fill(light, width, x, top, x + 8, top + 360, 35);
                x += 16;
            }
        }
        int lineHeight = height / 90;
        for (int y = height / 20; y + lineHeight < height - height / 20; y += lineHeight * 2) {
            int x = width / 20;
            int end = width - width / 20 - random.nextInt(width / 4);
            while (x < end) {
                int word = lineHeight * (1 + random.nextInt(5));
                for (int letter = x; letter < Math.min(end, x + word); letter += lineHeight / 2) {
                    for (int stroke = 0; stroke < 2; stroke++) {
                        int at = letter + random.nextInt(Math.max(1, lineHeight / 3));
                        fill(light, width, at, y + random.nextInt(4), at + Math.max(2, lineHeight / 10), y + lineHeight, 40);
                    }
                    int bar = y + random.nextInt(lineHeight);
                    fill(light, width, letter, bar, letter + lineHeight / 3, bar + Math.max(2, lineHeight / 10), 40);
                }
                x += word + lineHeight;
            }
        }
        if (scenario.qr) {
            Barcode code = BarcodeWriter.encode(BarcodeType.QR_CODE, TEXT);
            int module = 14;
            int left = width - (code.width() + 4) * module - width / 20;
            int top = height / 3;
            fill(light, width, left - 4 * module, top - 4 * module, left + (code.width() + 4) * module, top + (code.height() + 4) * module, 235);
            for (int row = 0; row < code.height(); row++) {
                for (int column = 0; column < code.width(); column++) {
                    if (code.isDark(column, row)) {
                        fill(light, width, left + column * module, top + row * module, left + (column + 1) * module, top + (row + 1) * module, 30);
                    }
                }
            }
        }
        for (int i = 0; i < frame.length; i++) {
            frame[i] = (byte) Math.max(0, Math.min(255, light[i] + random.nextInt(9) - 4));
        }
        return frame;
    }

    private static void fill(int[] light, int width, int x0, int y0, int x1, int y1, int value) {
        int height = light.length / width;
        for (int y = Math.max(0, y0); y < Math.min(height, y1); y++) {
            for (int x = Math.max(0, x0); x < Math.min(width, x1); x++) {
                light[y * width + x] = value;
            }
        }
    }

    /** The output of {@code scenario} read in a JVM of its own under {@code -Xmx}{@code megabytes}: {@code OK ...}, {@code OOM} or what it printed. */
    public static String inJvm(Scenario scenario, int megabytes) throws IOException, InterruptedException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process process = new ProcessBuilder(java, "-Xmx" + megabytes + "m", "-XX:+UseG1GC", "-cp", classPath(),
                PeakHeap.class.getName(), scenario.name())
                .redirectErrorStream(true).start();
        // The read prints one line at its end, so the pipe does not fill before it is read.
        if (!process.waitFor(10, TimeUnit.MINUTES)) {
            process.destroyForcibly();
            return "TIMEOUT";
        }
        String text = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        String[] lines = text.split("\n");
        return lines[lines.length - 1].trim();
    }

    /**
     * Where this class and the library are, all a read here needs: Maven's exec plugin loads them in a class loader
     * of its own, so the class path of this JVM does not name them.
     */
    private static String classPath() {
        List<String> parts = new ArrayList<>();
        for (Class<?> c : new Class<?>[]{PeakHeap.class, BarcodeReader.class}) {
            try {
                String part = Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
                if (!parts.contains(part)) {
                    parts.add(part);
                }
            } catch (java.net.URISyntaxException e) {
                throw new IllegalStateException(e);
            }
        }
        return String.join(java.io.File.pathSeparator, parts);
    }

    /** The least {@code -Xmx} in MB, to 4 MB, at which {@code scenario} returns what it returns with 4 GB. */
    static int least(Scenario scenario) throws IOException, InterruptedException {
        String reference = inJvm(scenario, 4096);
        if (!reference.startsWith("OK")) {
            throw new IllegalStateException(scenario + " with 4 GB: " + reference);
        }
        int low = 16;
        int high = 4096;
        while (high - low > 4) {
            int middle = (low + high) / 2;
            if (inJvm(scenario, middle).equals(reference)) {
                high = middle;
            } else {
                low = middle;
            }
        }
        System.err.printf(Locale.ROOT, "%s: %s%n", scenario, reference);
        return high;
    }
}
