/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Extra scan lines for sheets of repeating EAN-13 or UPC-A labels. */
public final class SheetRows {
    private static final int STEP = 3;
    private static final int MAX_CLUSTERS = 512;

    private SheetRows() {}

    private static final class Cluster {
        final String text;
        final int first;
        final boolean reversed;
        int last, count;
        private long leftSum, rightSum;

        Cluster(String text, int y, boolean reversed) {
            this.text = text;
            first = y;
            last = -1;
            this.reversed = reversed;
        }

        int left() { return (int) (leftSum / count); }
        int right() { return (int) (rightSum / count); }
        int x() { return (left() + right()) / 2; }
        int y() { return (first + last) / 2; }
        int width() { return right() - left() + 1; }

        void vote(int l, int r, int y) {
            if (y != last) {
                last = y;
                count++;
                leftSum += l;
                rightSum += r;
            }
        }
    }

    /** Crossings of the sharpened profile, in quarter pixels. Each end stays white. */
    private static int runs(int[] levels, int threshold, int[] runs) {
        int len = 0, previous = 0;
        boolean dark = false;
        int n = levels.length;
        for (int i = 1; i < n - 1; i++) {
            if ((levels[i] < threshold) != dark) {
                float at = i == 1 ? i : i - 0.5f
                        + (float) (levels[i - 1] - threshold) / (levels[i - 1] - levels[i]);
                int edge = Math.max(previous + 1, Math.round(at * OneDRow.FINE));
                runs[len++] = edge - previous;
                previous = edge;
                dark = !dark;
            }
        }
        if (dark) {
            runs[len++] = (n - 1) * OneDRow.FINE - previous;
            previous = (n - 1) * OneDRow.FINE;
        }
        runs[len++] = n * OneDRow.FINE - previous;
        return len;
    }

    private static List<Cluster> scan(GrayU8 image, boolean vertical, BooleanSupplier expired) {
        int n = vertical ? image.height : image.width;
        int lines = vertical ? image.width : image.height;
        var votes = new ArrayList<Cluster>();
        int[] sum = new int[n + 1];
        int[] runs = new int[n + 2];
        int[] sharp = new int[n];
        int[] local = new int[n];
        for (int y = STEP / 2; y < lines; y += STEP) {
            if (expired.getAsBoolean()) return List.of();
            int p = image.startIndex + (vertical ? y : image.stride * y);
            int inc = vertical ? image.stride : 1;
            for (int i = 0; i < n; i++, p += inc) sum[i + 1] = sum[i] + (image.data[p] & 255);
            // All three cuts share one sharpened row. Levels are twice the
            // original luminance, so 128 and 96 become 256 and 192.
            for (int i = 1; i < n - 1; i++) {
                int l = Math.max(0, i - 15), r = Math.min(n, i + 16);
                int threshold = (sum[r] - sum[l]) / (r - l) - 5;
                sharp[i] = 5 * (sum[i + 1] - sum[i]) - (sum[i + 2] - sum[i - 1]);
                local[i] = sharp[i] - 2 * threshold;
            }
            for (int method = 0; method < 3; method++) {
                int len = method == 0 ? runs(local, 0, runs) : runs(sharp, method == 1 ? 256 : 192, runs);
                // EAN-13 has 59 runs plus white space on both sides.
                if (len < 61) continue;
                if (!collect(runs, len, n, y, false, method == 2, votes)) return List.of();
                for (int i = 0; i < len / 2; i++) {
                    int t = runs[i];
                    runs[i] = runs[len - 1 - i];
                    runs[len - 1 - i] = t;
                }
                if (!collect(runs, len, n, y, true, method == 2, votes)) return List.of();
            }
        }
        return votes;
    }

    // Consume every symbol on the row, including those before the first EAN-13.
    // Abandon the entire pass on cluttered images that exceed the cluster limit.
    private static boolean collect(int[] runs, int len, int n, int y, boolean reversed, boolean shadows,
                                   List<Cluster> votes) {
        var full = OneDRow.View.of(runs, len);
        int index = 0, pos = 0;
        while (len - index >= 45) {
            var span = UpcEanDecoder.decodeSpan(full.sub(index, 0), false, false, true);
            if (span == null || span.right() < pos) break;
            while (index < len && pos <= span.right()) pos += runs[index++];
            if (span.kind() != UpcEanDecoder.Kind.EAN_13) continue;
            int left = reversed ? n - 1 - span.right() / OneDRow.FINE : span.left() / OneDRow.FINE;
            int right = reversed ? n - 1 - span.left() / OneDRow.FINE : span.right() / OneDRow.FINE;
            // An extra cut in the shadows can flip digits on very narrow bars.
            if (shadows && right - left + 1 < 190) continue;
            Cluster group = null;
            for (Cluster v : votes) {
                if (y - v.last <= 3 * STEP && v.reversed == reversed
                        && Math.abs(v.x() - (left + right) / 2) < (right - left) / 5
                        && span.text().equals(v.text)) {
                    group = v;
                    break;
                }
            }
            if (group == null) {
                if (votes.size() == MAX_CLUSTERS) return false;
                group = new Cluster(span.text(), y, reversed);
                votes.add(group);
            }
            group.vote(left, right, y);
        }
        return true;
    }

    /** Return 0 for horizontal scans, 1 for vertical scans and -1 for no evidence of a sheet. */
    public static int axis(List<BarcodeHit> found) {
        if (found.size() < 3) return -1;
        for (int axis = 0; axis < 2; axis++) {
            var texts = new HashSet<String>();
            for (var hit : found) {
                if (hit.symbology() != Symbology.EAN_13 && hit.symbology() != Symbology.UPC_A) continue;
                if (hit.corners().size() != 2) continue;
                var a = hit.corners().get(0);
                var b = hit.corners().get(1);
                double dx = Math.abs(b.x() - a.x()), dy = Math.abs(b.y() - a.y());
                if (axis == 0 ? dx > 4 * dy : dy > 4 * dx) {
                    texts.add(hit.symbology() == Symbology.UPC_A ? "0" + hit.text() : hit.text());
                    if (texts.size() >= 3) return axis;
                }
            }
        }
        return -1;
    }

    private static boolean overlaps(GrayU8 image, Cluster c, boolean vertical, List<BarcodeHit> existing) {
        return overlaps(image, c.x(), c.y(), c.width(), vertical, existing);
    }

    private static boolean overlaps(GrayU8 image, double center, double row, double width,
                                    boolean vertical, List<BarcodeHit> existing) {
        for (var h : existing) {
            if (!h.symbology().linear() || h.corners().size() != 2) continue;
            var a = h.corners().get(0);
            var b = h.corners().get(1);
            double x = (a.x() + b.x()) * 0.5, y = (a.y() + b.y()) * 0.5;
            if (Math.abs((vertical ? x : y) - row) < width * .65
                    && Math.abs((vertical ? y : x) - center) < width * .3
                    && !separated(image, vertical, (int) center, (int) row, (int) (vertical ? x : y), (int) width)) return true;
        }
        return false;
    }

    // A broad light strip between two nearby lines separates rows of labels.
    private static boolean separated(GrayU8 image, boolean vertical, int x, int a, int b, int width) {
        if (Math.min(a, b) < 0 || Math.max(a, b) >= (vertical ? image.width : image.height)
                || Math.abs(a - b) < width / 3) return false;
        int clear = 0;
        for (int line = Math.min(a, b) + 1; line < Math.max(a, b); line++) {
            boolean light = true;
            for (int i = x - width / 4; i <= x + width / 4; i += 2) {
                if ((vertical ? image.get(line, i) : image.get(i, line)) < 160) {
                    light = false;
                    break;
                }
            }
            clear = light ? clear + 1 : 0;
            if (clear >= Math.max(3, width / 32)) return true;
        }
        return false;
    }

    private static boolean conflict(GrayU8 image, boolean vertical, Cluster c, List<Cluster> all) {
        for (var v : all) {
            if (v.count >= 2 && !v.text.equals(c.text)
                    && Math.abs(c.x() - v.x()) < c.width() * .3
                    && Math.abs(c.y() - v.y()) < c.width() * .65
                    && !separated(image, vertical, c.x(), c.y(), v.y(), c.width())) return true;
        }
        return false;
    }

    public static List<BarcodeHit> read(GrayU8 image, boolean vertical, List<BarcodeHit> known,
                                        Set<Symbology> formats, BooleanSupplier expired) {
        var all = scan(image, vertical, expired);
        if (all.isEmpty()) return List.of();
        var extra = new ArrayList<BarcodeHit>();
        var checks = new HitCollector(image);
        all.sort(Comparator.comparingInt((Cluster c) -> -c.count));
        for (var c : all) {
            if (c.count < 3 || expired.getAsBoolean()) break;
            // Repeated rows can share the same rounding error, even with a valid check digit.
            // Keep at least 1.5 pixels per module over the 95 modules of the main symbol.
            if (2 * c.width() < 3 * 95) continue;
            if (overlaps(image, c, vertical, known) || overlaps(image, c, vertical, extra)
                    || conflict(image, vertical, c, all)) continue;
            boolean upc = c.text.startsWith("0") && formats.contains(Symbology.UPC_A);
            var type = upc ? Symbology.UPC_A : Symbology.EAN_13;
            if (!formats.contains(type)) continue;
            int l = c.left(), r = c.right(), y = c.y();
            int h = Math.max(4, Math.min(c.width() / 12, (c.last - c.first) / 2));
            double[] box = vertical ? new double[]{y - h, l, y - h, r, y + h, r, y + h, l}
                    : new double[]{l, y - h, r, y - h, r, y + h, l, y + h};
            // Confirm two separate lines, without letting a damaged third line
            // suppress the result. Stop fitting as soon as both have enough support.
            if (!SourceCheck.agrees(image, box, c.text, 0.80)) continue;
            ImagePoint a = vertical ? new ImagePoint(y, l) : new ImagePoint(l, y);
            ImagePoint b = vertical ? new ImagePoint(y, r) : new ImagePoint(r, y);
            int angle = (vertical ? 90 : 0) + (c.reversed ? 180 : 0);
            var hit = new BarcodeHit(upc ? c.text.substring(1) : c.text, type,
                    c.reversed ? List.of(b, a) : List.of(a, b), angle, .70, "sheet-rows");
            // Keep the ordinary source vetoes, but a proposed replacement
            // would no longer be the number established by the row votes.
            if (checks.keepsText(hit)) {
                extra.add(hit);
            }
        }
        return extra;
    }

    // Late reads continue to take precedence, even if they arrived after the extra rows.
    public static List<BarcodeHit> append(GrayU8 image, List<BarcodeHit> found, List<BarcodeHit> extra) {
        var out = new ArrayList<>(found);
        for (var hit : extra) {
            boolean vertical = hit.orientationDegrees() % 180 == 90;
            var a = hit.corners().get(0);
            var b = hit.corners().get(1);
            double row = vertical ? a.x() : a.y();
            double left = vertical ? a.y() : a.x();
            double right = vertical ? b.y() : b.x();
            if (!overlaps(image, (left + right) / 2, row, Math.abs(right - left) + 1, vertical, out)) out.add(hit);
        }
        return List.copyOf(out);
    }
}
