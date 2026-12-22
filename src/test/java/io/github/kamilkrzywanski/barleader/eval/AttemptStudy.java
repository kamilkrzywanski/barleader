/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.eval;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.EanAddOn;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.decode.BitmapDecoder;
import io.github.kamilkrzywanski.barleader.image.Geometry;
import io.github.kamilkrzywanski.barleader.image.GrayU8;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.function.LongSupplier;

import static io.github.kamilkrzywanski.barleader.image.GrayImages.from;

/** Learn one split for a rotated retail attempt. Keep the experiment out of the reader. */
public final class AttemptStudy {
    private static final ReadOptions FAST = ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE);

    record Trial(double ratio, long feature, long normal, long turn, String first, String rotated, String expected) {
        long cost(double threshold) {
            if (threshold == Double.POSITIVE_INFINITY) {
                return normal;
            }
            return feature + (ratio < threshold ? normal : turn + (rotated.isEmpty() ? normal : 0));
        }

        String result(double threshold) {
            return ratio >= threshold && !rotated.isEmpty() ? rotated : first;
        }
    }

    /** Minimize measured CPU including failed probes, rejecting splits that lose a correct read or add a wrong one. */
    static double learn(List<Trial> training) {
        double best = Double.POSITIVE_INFINITY;
        long cost = training.stream().mapToLong(Trial::normal).sum();
        for (int step = 10; step <= 80; step++) {
            double threshold = step / 10.0;
            long total = 0;
            boolean safe = true;
            for (Trial trial : training) {
                String after = trial.result(threshold);
                if (!after.equals(trial.first) && !after.equals(trial.expected)) {
                    safe = false;
                    break;
                }
                total += trial.cost(threshold);
            }
            if (safe && total < cost) {
                best = threshold;
                cost = total;
            }
        }
        return best;
    }

    static double ratio(GrayU8 image) {
        long dx = 1;
        long dy = 0;
        for (int y = 1; y < image.height; y += Math.max(1, image.height / 96)) {
            for (int x = 1; x < image.width; x += Math.max(1, image.width / 96)) {
                int value = image.get(x, y);
                dx += Math.abs(value - image.get(x - 1, y));
                dy += Math.abs(value - image.get(x, y - 1));
            }
        }
        return (double) dy / dx;
    }

    private static String text(List<BarcodeHit> hits) {
        if (hits.isEmpty()) {
            return "";
        }
        BarcodeHit hit = hits.get(0);
        return hit.symbology() == Symbology.UPC_A ? "0" + hit.text() : hit.text();
    }

    private static Trial time(GrayU8 image, String expected, LongSupplier clock) {
        long start = clock.getAsLong();
        double ratio = ratio(image);
        long measured = clock.getAsLong();
        String first = text(BarcodeReader.sequential().read(image.data, image.width, image.height, FAST));
        long normal = clock.getAsLong();
        var turned = Geometry.rotateOrthogonal(image, 90);
        String rotated = text(BitmapDecoder.read(turned.image(), turned.toSource(), "original-retail-90", 90, 0.80,
                EnumSet.of(Symbology.EAN_13, Symbology.UPC_A), false, false, EanAddOn.IGNORE));
        long end = clock.getAsLong();
        return new Trial(ratio, measured - start, normal - measured, end - normal, first, rotated, expected);
    }

    private static void report(List<Trial> data, double threshold) {
        long normal = 0;
        long predicted = 0;
        int changed = 0;
        int before = 0;
        int after = 0;
        for (Trial trial : data) {
            normal += trial.normal;
            predicted += trial.cost(threshold);
            String result = trial.result(threshold);
            if (!trial.first.equals(result)) {
                changed++;
                System.out.printf("expected=%s first=%s probe=%s%n", trial.expected, trial.first, result);
            }
            before += trial.first.equals(trial.expected) ? 1 : 0;
            after += result.equals(trial.expected) ? 1 : 0;
        }
        System.out.printf(Locale.ROOT, "n=%d threshold=%.1f correct=%d->%d changed=%d CPU=%.2f->%.2f ms%n",
                data.size(), threshold, before, after, changed, normal / 1e6, predicted / 1e6);
    }

    public static void run(Path directory, LongSupplier clock) throws IOException {
        List<Trial> training = new ArrayList<>();
        List<Trial> held = new ArrayList<>();
        try (var files = Files.walk(directory, 2)) {
            for (Path path : files.filter(p -> p.toString().endsWith(".png")).sorted().toList()) {
                String folder = path.getParent().getFileName().toString();
                if (!folder.matches("(ean13|upca)-[0-9]+")) {
                    continue;
                }
                String label = Files.readString(path.resolveSibling(path.getFileName().toString().replace(".png", ".txt"))).strip();
                String expected = label.length() == 12 ? "0" + label : label;
                GrayU8 image = from(ImageIO.read(path.toFile()));
                if (training.isEmpty() && held.isEmpty()) {
                    for (int i = 0; i < 10; i++) {
                        time(image, expected, clock);
                    }
                }
                List<Trial> group = folder.endsWith("-2") || folder.endsWith("-4") ? held : training;
                group.add(time(image, expected, clock));
                group.add(time(Geometry.rotateOrthogonal(image, 90).image(), expected, clock));
            }
        }
        if (training.isEmpty() || held.isEmpty()) {
            throw new IllegalArgumentException("Expected ZXing blackbox retail folders in " + directory);
        }
        double threshold = learn(training);
        report(training, threshold);
        report(held, threshold);
    }
}
