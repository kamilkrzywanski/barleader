/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.eval;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.decode.SourceCheck;
import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

import static io.github.kamilkrzywanski.barleader.eval.LabelReplay.SIDE;

/** Compare the existing attempt heuristic with independent measurements on a labelled frame. */
public final class ReadEvidence {
    private static final ReadOptions OPTIONS = ReadOptions.aggressive().findAll(true).timeBudgetMillis(Long.MAX_VALUE);

    static String key(BarcodeHit hit) {
        return hit.symbology() == Symbology.UPC_A ? "EAN_13/0" + hit.text() : hit.symbology() + "/" + hit.text();
    }

    private static List<BarcodeHit> read(byte[] pixels) {
        return BarcodeReader.sequential().read(pixels, SIDE, SIDE, OPTIONS);
    }

    // One physical label per frame. The same payload elsewhere is not evidence in a multi-label scene.
    private static List<String> repeat(byte[] pixels, boolean rotate) {
        byte[] other = new byte[pixels.length];
        for (int i = 0; i < pixels.length; i++) {
            if (rotate) {
                other[pixels.length - i - 1] = pixels[i];
            } else {
                int next = i % SIDE == SIDE - 1 ? i : i + 1;
                other[i] = (byte) (((pixels[i] & 255) + (pixels[next] & 255) + 1) / 2);
            }
        }
        return read(other).stream().map(ReadEvidence::key).toList();
    }

    static double fit(GrayU8 image, BarcodeHit hit) {
        if (hit.corners().size() != 2) {
            return Double.NaN;
        }
        var a = hit.corners().get(0);
        var b = hit.corners().get(1);
        double length = Math.hypot(b.x() - a.x(), b.y() - a.y());
        if (length < 8) {
            return Double.NaN;
        }
        double scale = Math.max(3, length / 24) / length;
        double nx = (a.y() - b.y()) * scale;
        double ny = (b.x() - a.x()) * scale;
        double[] area = {a.x() - nx, a.y() - ny, b.x() - nx, b.y() - ny, b.x() + nx, b.y() + ny, a.x() + nx, a.y() + ny};
        return switch (hit.symbology()) {
            case EAN_13 -> SourceCheck.fit(image, area, hit.text());
            case UPC_A -> SourceCheck.fit(image, area, "0" + hit.text());
            case EAN_8 -> SourceCheck.fitEan8(image, area, hit.text());
            case UPC_E -> SourceCheck.fitUpcE(image, area, hit.text());
            default -> Double.NaN;
        };
    }

    static String measure(int seed, int mask) {
        var frame = LabelReplay.frame(seed, mask);
        var original = read(frame.pixels());
        if (original.isEmpty()) {
            return seed + "\t" + mask + "\tempty\n";
        }
        var reversed = repeat(frame.pixels(), true);
        var shifted = repeat(frame.pixels(), false);
        GrayU8 image = new GrayU8(SIDE, SIDE);
        System.arraycopy(frame.pixels(), 0, image.data, 0, image.data.length);
        StringBuilder out = new StringBuilder();
        for (var hit : original) {
            String id = key(hit);
            String outcome = frame.matches(hit.symbology(), hit.text()) ? "right" : "other";
            out.append(String.format(Locale.ROOT, "%d\t%d\t%s\t%s\t%s\t%.3f\t%.4f\t%b\t%b%n",
                    seed, mask, outcome, hit.symbology(), hit.attempt(), hit.confidence(), fit(image, hit),
                    reversed.contains(id), shifted.contains(id)));
        }
        return out.toString();
    }

    public static void main(String[] args) {
        int start = Integer.parseInt(args[0]);
        int count = Integer.parseInt(args[1]);
        int mask = Integer.parseInt(args[2]);
        if (start < 0 || count < 1 || mask < 0 || mask > LabelReplay.ALL) {
            throw new IllegalArgumentException("Expected nonnegative start, positive count and mask 0..127");
        }
        IntStream.range(start, Math.addExact(start, count)).parallel()
                .mapToObj(seed -> measure(seed, mask)).forEachOrdered(System.out::print);
    }
}
