/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.image.BinaryBitmap;
import io.github.kamilkrzywanski.barleader.image.GrayLuminanceSource;
import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.util.HashSet;
import java.util.Set;

/**
 * An EAN-13 or UPC-A read checked against the unmodified image, after tapirscan's source
 * contradiction. Eleven lines parallel to the read's scan line, shifted across the bars by up to a
 * quarter of its length and reaching past both ends, are sampled from the original pixels and read
 * by the EAN row decoder with both binarizers at whole and quarter pixels. A read that none of
 * them repeats while two or more read another EAN-13 was a misread of that symbol: on the snapshot
 * images every such read had a wrong left half or wrong digits, and the text the lines agreed on
 * was the labelled one.
 */
public final class EanCrossCheck {
    private static final double[] OFFSETS = {-0.24, -0.18, -0.12, -0.08, -0.04, 0, 0.04, 0.08, 0.12, 0.18, 0.24};
    private static final double EXTEND = 0.15;
    private static final int REPEAT = 3;
    private static final int MIN_LINES = 2;

    /** What the lines say about a read. */
    public enum Verdict { KEEP, REPLACE, DROP }

    /** A verdict, and for {@link Verdict#REPLACE} the 13 digits the lines agree on. */
    public record Result(Verdict verdict, String text) {
        static final Result KEEP = new Result(Verdict.KEEP, null);
    }

    private EanCrossCheck() {
    }

    /**
     * Checks {@code text} (13 digits, or 12 of a UPC-A) read along the line from
     * ({@code x0}, {@code y0}) to ({@code x1}, {@code y1}) of {@code image}.
     */
    public static Result check(GrayU8 image, double x0, double y0, double x1, double y1, String text) {
        Lines read = lines(image, x0, y0, x1, y1, text);
        if (read == null) {
            return Result.KEEP;
        }
        int lines = 0;
        Set<String> texts = new HashSet<>();
        for (int r = 0; r < OFFSETS.length; r++) {
            if (read.same[r]) {
                return Result.KEEP;
            }
            if (read.other[r] != null) {
                lines++;
                texts.add(read.other[r]);
            }
        }
        if (lines < MIN_LINES) {
            int length = (int) Math.round(Math.hypot(x1 - x0, y1 - y0));
            if (length <= 190 && (x0 == x1 || y0 == y1)) {
                return narrow(image, x0, y0, x1, y1, length, text.length() == 12 ? "0" + text : text);
            }
            return Result.KEEP;
        }
        if (texts.size() == 1 && !read.mixed) {
            return new Result(Verdict.REPLACE, texts.iterator().next());
        }
        return new Result(Verdict.DROP, null);
    }

    // At under two pixels per module a wrong but checksum-valid digit can survive on
    // adjacent rows. Check the original grid at quarter-pixel precision before accepting
    // an unconfirmed axial read. A second label outside the scan line must not veto it.
    private static Result narrow(GrayU8 image, double x0, double y0, double x1, double y1, int length, String want) {
        int ux = (int) Math.signum(x1 - x0), uy = (int) Math.signum(y1 - y0);
        int startX = (int) Math.round(x0), startY = (int) Math.round(y0);
        int margin = (int) Math.round(EXTEND * length);
        int radius = length / 2;
        GrayU8 strip = new GrayU8(length + 2 * margin, 2 * radius + 1);
        for (int j = -radius; j <= radius; j++) {
            for (int i = -margin; i < length + margin; i++) {
                int x = startX + i * ux - j * uy;
                int y = startY + i * uy + j * ux;
                strip.set(i + margin, j + radius,
                        x < 0 || y < 0 || x >= image.width || y >= image.height ? 255 : image.get(x, y));
            }
        }
        BinaryBitmap bitmap = BinaryBitmap.global(new GrayLuminanceSource(strip));
        String challenger = null;
        int first = -1, last = -1;
        for (int y = 0; y < strip.height; y++) {
            for (int reverse = 0; reverse < 2; reverse++) {
                int[] runs = bitmap.runs(y, reverse == 1, 4);
                if (runs == null) {
                    continue;
                }
                UpcEanDecoder.Span span = UpcEanDecoder.decodeSpan(runs, false, false);
                if (span == null || span.kind() != UpcEanDecoder.Kind.EAN_13) {
                    continue;
                }
                if (span.text().equals(want) || challenger != null && !challenger.equals(span.text())) {
                    return Result.KEEP;
                }
                challenger = span.text();
                if (first < 0) {
                    first = y;
                }
                last = y;
            }
        }
        if (last - first < 3) {
            return Result.KEEP;
        }
        double half = Math.max(3, length / 24.0);
        double nx = -uy * half, ny = ux * half;
        double[] area = {x0 - nx, y0 - ny, x1 - nx, y1 - ny, x1 + nx, y1 + ny, x0 + nx, y0 + ny};
        double fit = SourceCheck.fit(image, area, challenger);
        double prior = SourceCheck.fit(image, area, want);
        if (!(fit > prior)) {
            return Result.KEEP;
        }
        // A blank gap or a change of bars between the supporting rows and the
        // original hit can separate two stacked labels. Never combine those.
        double[] previous = new double[length], current = new double[length];
        int begin = Math.min(first, radius);
        for (int y = begin; y <= Math.max(last, radius); y++) {
            for (int x = 0; x < length; x++) {
                current[x] = strip.get(x + margin, y);
            }
            if (y != begin && !HitCollector.matchingRows(previous, current)) {
                return Result.KEEP;
            }
            double[] swap = previous;
            previous = current;
            current = swap;
        }
        // Let the reader continue. The challenger needs its own normal read
        // to establish the output format, orientation and any supplement.
        return new Result(Verdict.DROP, null);
    }

    /**
     * Whether one of the lines beside the read of {@code text} along ({@code x0}, {@code y0}) to
     * ({@code x1}, {@code y1}) repeats it; true also when the line is too short or too long to tell.
     */
    public static boolean repeated(GrayU8 image, double x0, double y0, double x1, double y1, String text) {
        Lines read = lines(image, x0, y0, x1, y1, text);
        if (read == null) {
            return true;
        }
        for (boolean same : read.same) {
            if (same) {
                return true;
            }
        }
        return false;
    }

    /**
     * What each line read: {@code same} whether it repeats the text, {@code other} the first other
     * EAN-13 it read, and {@code mixed} whether a line read two others.
     */
    private record Lines(boolean[] same, String[] other, boolean mixed) {
    }

    /** The lines beside a read of {@code text}, or null when the line is too short or too long to tell. */
    private static Lines lines(GrayU8 image, double x0, double y0, double x1, double y1, String text) {
        double length = Math.hypot(x1 - x0, y1 - y0);
        if (image == null || length < 20 || !Double.isFinite(length)) {
            return null;
        }
        String want = text.length() == 12 ? "0" + text : text;
        double ux = (x1 - x0) / length;
        double uy = (y1 - y0) / length;
        double extend = EXTEND * length;
        int width = (int) Math.round(length + 2 * extend);
        if (width > 8192) {
            return null;
        }
        GrayU8 strip = new GrayU8(width, OFFSETS.length * REPEAT);
        for (int r = 0; r < OFFSETS.length; r++) {
            double off = OFFSETS[r] * length;
            for (int x = 0; x < width; x++) {
                double t = x - extend;
                byte value = (byte) Math.round(bilinear(image, x0 + ux * t - uy * off, y0 + uy * t + ux * off));
                for (int k = 0; k < REPEAT; k++) {
                    strip.data[(r * REPEAT + k) * width + x] = value;
                }
            }
        }
        boolean[] same = new boolean[OFFSETS.length];
        String[] other = new String[OFFSETS.length];
        boolean mixed = false;
        GrayLuminanceSource source = new GrayLuminanceSource(strip);
        for (BinaryBitmap bitmap : new BinaryBitmap[]{BinaryBitmap.hybrid(source), BinaryBitmap.global(source)}) {
            for (int scale : new int[]{1, 4}) {
                for (int r = 0; r < OFFSETS.length; r++) {
                    int y = r * REPEAT + REPEAT / 2;
                    for (boolean reversed : new boolean[]{false, true}) {
                        int[] runs = bitmap.runs(y, reversed, scale);
                        if (runs == null) {
                            continue;
                        }
                        UpcEanDecoder.Span span = UpcEanDecoder.decodeSpan(runs, false, false);
                        if (span == null || span.kind() != UpcEanDecoder.Kind.EAN_13) {
                            continue;
                        }
                        if (span.text().equals(want)) {
                            same[r] = true;
                        } else if (other[r] == null) {
                            other[r] = span.text();
                        } else if (!other[r].equals(span.text())) {
                            mixed = true;
                        }
                    }
                }
            }
        }
        return new Lines(same, other, mixed);
    }

    private static double bilinear(GrayU8 g, double x, double y) {
        if (!(x >= 0 && y >= 0 && x <= g.width - 1 && y <= g.height - 1)) {
            return 255;
        }
        int ix = (int) x;
        int iy = (int) y;
        int x1 = Math.min(ix + 1, g.width - 1);
        int y1 = Math.min(iy + 1, g.height - 1);
        double fx = x - ix;
        double fy = y - iy;
        int row0 = g.startIndex + iy * g.stride;
        int row1 = g.startIndex + y1 * g.stride;
        double top = (g.data[row0 + ix] & 255) * (1 - fx) + (g.data[row0 + x1] & 255) * fx;
        double bottom = (g.data[row1 + ix] & 255) * (1 - fx) + (g.data[row1 + x1] & 255) * fx;
        return top * (1 - fy) + bottom * fy;
    }
}
