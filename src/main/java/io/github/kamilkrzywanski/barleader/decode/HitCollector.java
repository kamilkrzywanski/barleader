/*
 * Copyright 2016 Nu-book Inc.
 * Copyright 2016 ZXing authors
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntBinaryOperator;

/**
 * Drops empty payloads and keeps one hit when the same payload sits on the same spot. A UPC-E
 * that is the left half of an EAN-13 or UPC-A also read is dropped, whichever came first, and of
 * two retail texts read from the bars of one symbol the one the frame shows stays
 * ({@link #clearer}).
 */
public final class HitCollector {
    private static final double MERGE_DISTANCE_SQ = 80.0 * 80.0;
    /** Rows between two scan lines are compared this many pixels apart. */
    private static final double BAR_STEP = 4.0;
    /** Each row along the way must correlate this well with the one before it. */
    private static final double BAR_CORRELATION = 0.6;

    // 0.60 would lose a real second label in KAIST 20200916_213138 (score 0.598).
    private static final double MIN_SHORT_FIT = 0.55;

    private final List<BarcodeHit> hits = new ArrayList<>();
    /** The image the corners are in, or {@code null} when only the geometry is known. */
    private final GrayU8 image;
    private final IntBinaryOperator samples;
    private boolean checkedPrint;
    private EanHalves.Found invalidPrint;

    public HitCollector() {
        this(null);
    }

    public HitCollector(GrayU8 image) {
        this(image, null);
    }

    public HitCollector(GrayU8 image, IntBinaryOperator samples) {
        this.image = image;
        this.samples = samples;
    }

    /** The sheet reader already confirmed these exact digits across several rows. */
    boolean keepsText(BarcodeHit hit) {
        return hit.equals(crossChecked(hit, true));
    }

    public boolean add(BarcodeHit hit) {
        if (hit.text().isBlank()) {
            return false;
        }
        if (Code128Fit.conflictsWithGs1(image, hit)) {
            return false;
        }
        BarcodeHit checked = crossChecked(hit, true);
        return checked != null && addChecked(checked);
    }

    /** The two disjoint row groups agree. A few damaged individual rows must not rewrite them. */
    public boolean addEarlyMedian(BarcodeHit hit) {
        BarcodeHit checked = crossChecked(hit, false);
        return checked != null && !checked.text().isBlank() && addChecked(checked);
    }

    private boolean addChecked(BarcodeHit hit) {
        if (hits.stream().anyMatch(existing -> leftHalf(hit, existing))) {
            return false;
        }
        hits.removeIf(existing -> leftHalf(existing, hit));
        for (int i = 0; i < hits.size(); i++) {
            int verdict = clearer(hits.get(i), hit);
            if (verdict < 0) {
                return false;
            }
            if (verdict > 0) {
                hits.remove(i--);
            }
        }
        for (int i = 0; i < hits.size(); i++) {
            BarcodeHit existing = hits.get(i);
            if (existing.symbology() == hit.symbology()
                    && existing.text().equals(hit.text())
                    && (close(existing, hit) || sameBars(existing.corners(), hit.corners()))) {
                if (hit.confidence() > existing.confidence()) {
                    hits.set(i, hit);
                }
                return false;
            }
        }
        hits.add(hit);
        return true;
    }

    /**
     * The six L- and G-coded digits on the left of an EAN-13 are a UPC-E between its guards: a
     * crop that cuts the symbol in the middle reads {@code 10004924} from {@code 4000492512476}.
     * BarBeR's Muenster photos gave ten such texts in {@code findAll} once fast mode searched
     * band crops. The six digits of the UPC-E are then digits 2 to 7 of the EAN-13.
     */
    public boolean leftHalf(BarcodeHit upcE, BarcodeHit full) {
        if (upcE.symbology() != Symbology.UPC_E || upcE.text().length() != 8) {
            return false;
        }
        String ean;
        if (full.symbology() == Symbology.EAN_13 && full.text().length() == 13) {
            ean = full.text();
        } else if (full.symbology() == Symbology.UPC_A && full.text().length() == 12) {
            ean = "0" + full.text();
        } else {
            return false;
        }
        List<ImagePoint> line = full.corners();
        List<ImagePoint> shortLine = upcE.corners();
        if (!ean.regionMatches(1, upcE.text(), 1, 6) || line.size() != 2 || shortLine.size() != 2) {
            return false;
        }
        // Scan lines may run in either direction. A false UPC-E spans an end guard and the
        // centre guard. Even nearby rows can belong to distinct labels separated by a blank gap.
        ImagePoint a = line.get(0);
        ImagePoint b = line.get(1);
        ImagePoint middle = new ImagePoint((a.x() + b.x()) / 2, (a.y() + b.y()) / 2);
        ImagePoint p = shortLine.get(0);
        ImagePoint q = shortLine.get(1);
        // Both lines can be oblique, even perpendicular to each other. A strict
        // intersection puts them on the same label without assuming an axial scan.
        if (intersect(a, b, p, q)) {
            return true;
        }
        return matchesHalf(p, q, a, middle) || matchesHalf(p, q, b, middle);
    }

    private boolean matchesHalf(ImagePoint p, ImagePoint q, ImagePoint end, ImagePoint middle) {
        double dx = middle.x() - end.x();
        double dy = middle.y() - end.y();
        double length = Math.hypot(dx, dy);
        if (image == null) {
            double tolerance = length / 4;
            return (maxAbs(p, end) < tolerance && maxAbs(q, middle) < tolerance)
                    || (maxAbs(q, end) < tolerance && maxAbs(p, middle) < tolerance);
        }
        if (length < 8) {
            return false;
        }
        // An oblique row can traverse the same bars at twice the length of the
        // axial scan. Project both endpoints onto the half before comparing rows.
        double u = ((p.x() - end.x()) * dx + (p.y() - end.y()) * dy) / (length * length);
        double v = ((q.x() - end.x()) * dx + (q.y() - end.y()) * dy) / (length * length);
        double span = Math.abs(v - u);
        if (Math.abs(Math.min(u, v)) > 0.2 || Math.abs(Math.max(u, v) - 1) > 0.2 || Math.abs(span - 1) > 0.2) {
            return false;
        }
        ImagePoint a = new ImagePoint(end.x() + u * dx, end.y() + u * dy);
        ImagePoint b = new ImagePoint(end.x() + v * dx, end.y() + v * dy);
        return continuousBars(a, b, p, q, span * length);
    }

    /** By how much the frame must follow one text more closely than another for it to be the text of the bars. */
    private static final double CLEARER = 0.05;

    /**
     * Which of two texts read from the bars of one EAN-13, UPC-A, EAN-8 or UPC-E the frame shows:
     * one symbol has one text. With {@code findAll} a variant of the frame, most often its mean
     * threshold or the frame turned by 180 degrees, read a second text from the bars of a symbol
     * already read on 49 snapshot images, 38 of which the frame decides: an EAN-13 with the right half of the first and another
     * left half, or a UPC-E with other digits. Each text is drawn in its own layout along the scan
     * line of each hit ({@link SourceCheck#fit(GrayU8, double[], String)}). Negative keeps
     * {@code existing}, positive keeps {@code hit}. A tie or a disagreement keeps both,
     * as two symbols printed one under the other on a Japanese book are two texts.
     */
    private int clearer(BarcodeHit existing, BarcodeHit hit) {
        if (image == null || existing.corners().size() != 2 || hit.corners().size() != 2 || !retail(existing) || !retail(hit)
                || gtin(existing).equals(gtin(hit)) || !sameBars(existing.corners(), hit.corners())) {
            return 0;
        }
        double onFirst = fit(hit, existing) - fit(existing, existing);
        double onSecond = fit(hit, hit) - fit(existing, hit);
        if (onFirst * onSecond <= 0) {
            return 0;
        }
        int winner = onFirst > 0 ? 1 : -1;
        if (Math.abs(onFirst) > CLEARER && Math.abs(onSecond) > CLEARER) {
            return winner;
        }
        if (existing.symbology() != Symbology.EAN_13 || hit.symbology() != Symbology.EAN_13) {
            return 0;
        }
        return confirmedBetween(existing, hit, winner, onFirst + onSecond) ? winner : 0;
    }

    /**
     * On three blurred EAN-13 photos the correct text won on both lines, but by less
     * than 0.05 on at least one. Require all five positions to agree and their summed
     * advantage to exceed that margin. Avoid counting nearly coincident rows five times.
     */
    private boolean confirmedBetween(BarcodeHit existing, BarcodeHit hit, int winner, double margin) {
        ImagePoint a = existing.corners().get(0);
        ImagePoint b = existing.corners().get(1);
        ImagePoint c = hit.corners().get(0);
        ImagePoint d = hit.corners().get(1);
        if ((b.x() - a.x()) * (d.x() - c.x()) + (b.y() - a.y()) * (d.y() - c.y()) < 0) {
            ImagePoint tmp = c;
            c = d;
            d = tmp;
        }
        // Project the gap between the midpoints onto each normal. Four intervals
        // need at least four pixels of separation in either scan direction.
        if (normalGap(a, b, c, d) < 4 || normalGap(c, d, a, b) < 4) {
            return false;
        }
        for (int i = 1; i < 4; i++) {
            ImagePoint start = between(a, c, i / 4.0);
            ImagePoint end = between(b, d, i / 4.0);
            double diff = fit(hit, start, end) - fit(existing, start, end);
            if (diff * winner <= 0) {
                return false;
            }
            margin += diff;
        }
        return Math.abs(margin) > CLEARER;
    }

    private static double normalGap(ImagePoint a, ImagePoint b, ImagePoint c, ImagePoint d) {
        return Math.abs(side(a, b, c) + side(a, b, d)) / (2 * Math.hypot(b.x() - a.x(), b.y() - a.y()));
    }

    private static ImagePoint between(ImagePoint a, ImagePoint b, double t) {
        return new ImagePoint(a.x() + t * (b.x() - a.x()), a.y() + t * (b.y() - a.y()));
    }

    private static boolean retail(BarcodeHit hit) {
        return hit.symbology() == Symbology.EAN_13 && hit.text().length() == 13 || hit.symbology() == Symbology.UPC_A && hit.text().length() == 12
                || (hit.symbology() == Symbology.EAN_8 || hit.symbology() == Symbology.UPC_E) && hit.text().length() == 8;
    }

    /** The thirteen digits of an EAN-13, or of a UPC-A as the EAN-13 it is; a short code as its symbology and text. */
    private static String gtin(BarcodeHit hit) {
        return hit.symbology() == Symbology.UPC_A ? "0" + hit.text() : hit.symbology() == Symbology.EAN_13 ? hit.text() : hit.symbology() + hit.text();
    }

    /** How closely the frame follows the text of {@code hit} along the scan line of {@code line}. */
    private double fit(BarcodeHit hit, BarcodeHit line) {
        return fit(hit, line.corners().get(0), line.corners().get(1));
    }

    private double fit(BarcodeHit hit, ImagePoint a, ImagePoint b) {
        double length = Math.hypot(b.x() - a.x(), b.y() - a.y());
        if (length < 8) {
            return -1;
        }
        double[] around = outline(a, b, length);
        return switch (hit.symbology()) {
            case EAN_8 -> SourceCheck.fitEan8(image, around, hit.text());
            case UPC_E -> SourceCheck.fitUpcE(image, around, hit.text());
            default -> SourceCheck.fit(image, around, gtin(hit));
        };
    }

    private static double[] outline(ImagePoint a, ImagePoint b, double length) {
        // Three lines a twelfth of the length apart at most, three pixels at least.
        double half = Math.max(3, length / 24);
        double nx = -(b.y() - a.y()) / length * half;
        double ny = (b.x() - a.x()) / length * half;
        return new double[]{a.x() - nx, a.y() - ny, b.x() - nx, b.y() - ny, b.x() + nx, b.y() + ny, a.x() + nx, a.y() + ny};
    }

    public boolean isEmpty() {
        return hits.isEmpty();
    }

    public List<BarcodeHit> list() {
        return List.copyOf(hits);
    }

    private static boolean close(BarcodeHit left, BarcodeHit right) {
        ImagePoint a = center(left);
        ImagePoint b = center(right);
        if (a == null || b == null) {
            return true;
        }
        double dx = a.x() - b.x();
        double dy = a.y() - b.y();
        return dx * dx + dy * dy <= MERGE_DISTANCE_SQ
                || sameLinearSymbol(left.corners(), right.corners())
                || crossingLines(left.corners(), right.corners())
                || sameMatrixSymbol(left.corners(), right.corners());
    }

    /**
     * One 2D symbol found twice, as {@code Barcode::operator==} in zxing-cpp has it for matrix codes:
     * the centre of one hit lies inside the other. A partial detection, such as the left row
     * indicator of a PDF417 that the erasures still correct, sits on the outline rather than in it,
     * so the outline here is the box around the corners grown by a twentieth of its larger side.
     */
    private static boolean sameMatrixSymbol(List<ImagePoint> left, List<ImagePoint> right) {
        if (left.size() < 3 && right.size() < 3) {
            return false;
        }
        return insideGrownBox(center(left), right) || insideGrownBox(center(right), left);
    }

    private static boolean insideGrownBox(ImagePoint point, List<ImagePoint> corners) {
        if (corners.size() < 3) {
            return false;
        }
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        for (ImagePoint corner : corners) {
            minX = Math.min(minX, corner.x());
            minY = Math.min(minY, corner.y());
            maxX = Math.max(maxX, corner.x());
            maxY = Math.max(maxY, corner.y());
        }
        double margin = Math.max(maxX - minX, maxY - minY) / 20;
        return point.x() >= minX - margin && point.x() <= maxX + margin && point.y() >= minY - margin && point.y() <= maxY + margin;
    }

    /**
     * Two scan lines of one linear symbol, as {@code Barcode::operator==} in zxing-cpp has it: one
     * starts less than half the length of the other away from it, and their lengths differ by less
     * than a fifth. A tall symbol read on rows far apart is then still one hit.
     */
    private static boolean sameLinearSymbol(List<ImagePoint> left, List<ImagePoint> right) {
        if (left.size() != 2 || right.size() != 2) {
            return false;
        }
        double length = maxAbs(left.get(0), left.get(1));
        double start = Math.min(maxAbs(right.get(0), left.get(0)), maxAbs(right.get(1), left.get(0)));
        return start < length / 2 && Math.abs(length - maxAbs(right.get(0), right.get(1))) < length / 5;
    }

    /**
     * Two scan lines that cross, or nearly touch, read the same bars: a band crop reads a level EAN
     * along a slant through it, and its line crosses the row the ladder read, as on 13 Arte-Lab
     * photos in {@code findAll}. "Nearly" is a twentieth of the shorter line, less than the quiet
     * zones between two symbols of the same text placed end to end.
     */
    private static boolean crossingLines(List<ImagePoint> left, List<ImagePoint> right) {
        if (left.size() != 2 || right.size() != 2) {
            return false;
        }
        ImagePoint p0 = left.get(0);
        ImagePoint p1 = left.get(1);
        ImagePoint q0 = right.get(0);
        ImagePoint q1 = right.get(1);
        double shorter = Math.min(Math.hypot(p1.x() - p0.x(), p1.y() - p0.y()), Math.hypot(q1.x() - q0.x(), q1.y() - q0.y()));
        if (intersect(p0, p1, q0, q1)) {
            return true;
        }
        double gap = Math.min(Math.min(toSegment(q0, p0, p1), toSegment(q1, p0, p1)),
                Math.min(toSegment(p0, q0, q1), toSegment(p1, q0, q1)));
        return gap <= shorter / 20;
    }

    private static boolean intersect(ImagePoint p0, ImagePoint p1, ImagePoint q0, ImagePoint q1) {
        return side(p0, p1, q0) * side(p0, p1, q1) < 0 && side(q0, q1, p0) * side(q0, q1, p1) < 0;
    }

    /** Which side of the line a–b the point p is on: the sign of the cross product. */
    private static double side(ImagePoint a, ImagePoint b, ImagePoint p) {
        return (b.x() - a.x()) * (p.y() - a.y()) - (b.y() - a.y()) * (p.x() - a.x());
    }

    private static double toSegment(ImagePoint p, ImagePoint a, ImagePoint b) {
        double dx = b.x() - a.x();
        double dy = b.y() - a.y();
        double lengthSq = dx * dx + dy * dy;
        double t = lengthSq == 0 ? 0 : Math.max(0, Math.min(1, ((p.x() - a.x()) * dx + (p.y() - a.y()) * dy) / lengthSq));
        return Math.hypot(p.x() - a.x() - t * dx, p.y() - a.y() - t * dy);
    }

    /**
     * Two scan lines of one tall linear symbol too far apart for {@link #sameLinearSymbol}: the
     * ladder reads a Code 93 at its bottom row and the band search at its top, 173 px apart on a
     * 272 px symbol, where two symbols of the same text stacked that close are also possible. The
     * lines must run within 35° of each other with about the same span, and the bars must run unbroken from one to
     * the other: every row between them, {@link #BAR_STEP} px apart, correlates with the row before.
     * The gap between two stacked symbols, blank or with their text, breaks that.
     */
    private boolean sameBars(List<ImagePoint> left, List<ImagePoint> right) {
        if (image == null || left.size() != 2 || right.size() != 2) {
            return false;
        }
        ImagePoint a0 = left.get(0);
        ImagePoint a1 = left.get(1);
        boolean swap = Math.hypot(right.get(1).x() - a0.x(), right.get(1).y() - a0.y())
                < Math.hypot(right.get(0).x() - a0.x(), right.get(0).y() - a0.y());
        ImagePoint b0 = right.get(swap ? 1 : 0);
        ImagePoint b1 = right.get(swap ? 0 : 1);
        double ax = a1.x() - a0.x();
        double ay = a1.y() - a0.y();
        double length = Math.hypot(ax, ay);
        double bx = b1.x() - b0.x();
        double by = b1.y() - b0.y();
        if (length < 8 || Math.abs(length - Math.hypot(bx, by)) > length / 5
                || (ax * bx + ay * by) / (length * Math.hypot(bx, by)) < 0.82) {
            return false;
        }
        // the start of one line must lie across from the start of the other, not shifted along it
        double along = ((b0.x() - a0.x()) * ax + (b0.y() - a0.y()) * ay) / length;
        if (Math.abs(along) > length / 5) {
            return false;
        }
        return continuousBars(a0, a1, b0, b1, length);
    }

    private boolean continuousBars(ImagePoint a0, ImagePoint a1, ImagePoint b0, ImagePoint b1, double length) {
        double gap = Math.max(Math.hypot(b0.x() - a0.x(), b0.y() - a0.y()), Math.hypot(b1.x() - a1.x(), b1.y() - a1.y()));
        int steps = Math.max(1, (int) Math.ceil(gap / BAR_STEP));
        int samples = (int) Math.ceil(length);
        double[] previous = row(a0, a1, b0, b1, 0.0, samples);
        for (int s = 1; s <= steps; s++) {
            double[] next = row(a0, a1, b0, b1, (double) s / steps, samples);
            if (!matchingRows(previous, next)) {
                return false;
            }
            previous = next;
        }
        return true;
    }

    /** Gray values along the line a fraction {@code t} of the way from a0–a1 to b0–b1. */
    private double[] row(ImagePoint a0, ImagePoint a1, ImagePoint b0, ImagePoint b1, double t, int samples) {
        double x0 = a0.x() + t * (b0.x() - a0.x());
        double y0 = a0.y() + t * (b0.y() - a0.y());
        double x1 = a1.x() + t * (b1.x() - a1.x());
        double y1 = a1.y() + t * (b1.y() - a1.y());
        double[] values = new double[samples];
        for (int i = 0; i < samples; i++) {
            double f = samples == 1 ? 0.0 : (double) i / (samples - 1);
            int x = Math.min(image.width - 1, Math.max(0, (int) Math.round(x0 + f * (x1 - x0))));
            int y = Math.min(image.height - 1, Math.max(0, (int) Math.round(y0 + f * (y1 - y0))));
            values[i] = image.get(x, y);
        }
        return values;
    }

    /** Pearson correlation; a flat row, such as a blank gap, correlates with nothing. */
    static boolean matchingRows(double[] previous, double[] next) {
        return correlation(previous, next) >= BAR_CORRELATION;
    }

    private static double correlation(double[] p, double[] q) {
        double mp = 0.0;
        double mq = 0.0;
        for (int i = 0; i < p.length; i++) {
            mp += p[i];
            mq += q[i];
        }
        mp /= p.length;
        mq /= q.length;
        double pq = 0.0;
        double pp = 0.0;
        double qq = 0.0;
        for (int i = 0; i < p.length; i++) {
            pq += (p[i] - mp) * (q[i] - mq);
            pp += (p[i] - mp) * (p[i] - mp);
            qq += (q[i] - mq) * (q[i] - mq);
        }
        return pp < 1e-9 || qq < 1e-9 ? 0.0 : pq / Math.sqrt(pp * qq);
    }

    private static double maxAbs(ImagePoint a, ImagePoint b) {
        return Math.max(Math.abs(a.x() - b.x()), Math.abs(a.y() - b.y()));
    }

    private static ImagePoint center(BarcodeHit hit) {
        return hit.corners().isEmpty() ? null : center(hit.corners());
    }

    private static ImagePoint center(List<ImagePoint> corners) {
        double x = 0.0;
        double y = 0.0;
        for (ImagePoint corner : corners) {
            x += corner.x();
            y += corner.y();
        }
        return new ImagePoint(x / corners.size(), y / corners.size());
    }

    /**
     * An EAN or UPC-A with its scan line, checked against the image:
     * kept, given the text the lines beside it agree on, or dropped when they read several others.
     */
    private BarcodeHit crossChecked(BarcodeHit hit, boolean allowReplacement) {
        if (allowReplacement && image != null && hit.corners().size() == 2 && hit.symbology() == Symbology.EAN_8) {
            String alternative = PixelEan.alternativeEight(image, hit, samples);
            if (alternative != null) {
                if (!UpcEanDecoder.gtin(alternative)) {
                    return null;
                }
                return new BarcodeHit(alternative, hit.symbology(), hit.corners(), hit.orientationDegrees(),
                        hit.confidence(), hit.attempt() + "-checked", null, hit.addOn());
            }
        }
        if (image == null || hit.corners().size() != 2
                || hit.symbology() != Symbology.EAN_13 && hit.symbology() != Symbology.UPC_A) {
            return hit;
        }
        ImagePoint a = hit.corners().get(0);
        ImagePoint b = hit.corners().get(1);
        BarcodeHit confirmed = verifyLines(hit, allowReplacement, a, b);
        // Preserve the independent row groups of the median and the registered PDF grid.
        if (confirmed == null || !allowReplacement || confirmed.attempt().equals(BitmapDecoder.INK_GRID)) {
            return confirmed;
        }
        // Limit this check to the narrow labels tested (roughly one to two pixels per module).
        double length = Math.hypot(b.x() - a.x(), b.y() - a.y());
        if (length >= 90 && length <= 210 && retail(confirmed)
                && SourceCheck.invalidPrint(image, outline(a, b, length), gtin(confirmed))) {
            return null;
        }
        // A subpixel fit can distinguish the printed digits even when the runs cannot.
        if (!PixelEan.ATTEMPT.equals(hit.attempt()) && contradictsPrint(a, b)) {
            return null;
        }
        return confirmed;
    }

    private boolean contradictsPrint(ImagePoint a, ImagePoint b) {
        double width = Math.abs(b.x() - a.x());
        // PixelEan fits about 50 to 101 pixels. Allow for endpoint errors on the scan line.
        if (!PixelEan.supports(image) || width < 38 || width > 113 || Math.abs(a.y() - b.y()) > 8) {
            return false;
        }
        // Every attempt uses this same source image. Check the candidate row separately.
        if (!checkedPrint) {
            invalidPrint = PixelEan.invalidPrint(image);
            checkedPrint = true;
        }
        return invalidPrint != null && Math.abs(Math.min(a.x(), b.x()) - invalidPrint.left()) < 6
                && Math.abs(Math.max(a.x(), b.x()) - invalidPrint.right()) < 6
                && PixelEan.samePrintOnRow(image, (int) Math.round((a.y() + b.y()) / 2), invalidPrint);
    }

    private BarcodeHit verifyLines(BarcodeHit hit, boolean allowReplacement, ImagePoint a, ImagePoint b) {
        EanCrossCheck.Result result = EanCrossCheck.check(image, a.x(), a.y(), b.x(), b.y(), hit.text());
        switch (result.verdict()) {
            case DROP:
                return null;
            case REPLACE:
                // A thresholded PDF can decode to the same wrong digits on
                // every raw row. The registered grid already agrees across three rows.
                if (!allowReplacement || hit.attempt().equals(BitmapDecoder.INK_GRID)
                        || hit.attempt().equals(BitmapDecoder.COVERAGE)) {
                    return hit;
                }
                String text = result.text();
                Symbology symbology = Symbology.EAN_13;
                if (hit.symbology() == Symbology.UPC_A && text.charAt(0) == '0') {
                    symbology = Symbology.UPC_A;
                    text = text.substring(1);
                }
                return new BarcodeHit(text, symbology, hit.corners(), hit.orientationDegrees(), hit.confidence(),
                        hit.attempt() + "-checked", null, hit.addOn());
            default:
                // At less than about 1.5 pixels per module, even unrelated stripes can fit
                // a checksum-valid EAN. Check the original pixels only for the fitted text,
                // leaving independent corrections from neighbouring rows intact.
                if ("ean-fit".equals(hit.attempt()) && Math.hypot(b.x() - a.x(), b.y() - a.y()) < 143
                        && fit(hit, a, b) < MIN_SHORT_FIT) {
                    return null;
                }
                return hit;
        }
    }
}
