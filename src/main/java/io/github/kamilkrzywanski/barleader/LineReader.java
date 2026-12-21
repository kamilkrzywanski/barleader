/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.decode.ProfileLines;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.retail.RetailEngine;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** Profile lines and retail rows across boxes, in the order their hits are considered. */
final class LineReader {
    private LineReader() {
    }

    /** The attempt of a read of {@link ProfileLines} that only two lines of its box agree on. */
    static final String PAIR = "scan-line-2";
    /** The attempts of a read of {@link RetailEngine}: on three rows or more, and on two. */
    static final String ROWS = "scan-rows";
    private static final String ROW_PAIR = "scan-rows-2";
    /** The attempts of an EAN-8 read of {@link RetailEngine}: on three rows or more, and on two. */
    static final String SHORT_ROWS = "scan-rows-8";
    private static final String SHORT_ROW_PAIR = "scan-rows-8-2";
    /** The attempts of a UPC-E read of {@link RetailEngine}: on three rows or more, and on two. */
    static final String E_ROWS = "scan-rows-e";
    private static final String E_ROW_PAIR = "scan-rows-e-2";
    /** What {@link ProfileLines} reads: the codes with a check that two lines of a box confirm; the short retail codes have too few digits for that. */
    private static final Set<Symbology> LINE_FORMATS = EnumSet.of(Symbology.EAN_13, Symbology.UPC_A, Symbology.CODE_128);

    /**
     * Those of {@code formats} the lines read. They read no supplement, so EAN-13 and UPC-A are
     * left to the rows of the crops when one is asked for or required.
     */
    static Set<Symbology> formats(Set<Symbology> formats, EanAddOn addOn) {
        Set<Symbology> read = EnumSet.copyOf(formats);
        read.retainAll(LINE_FORMATS);
        if (addOn != EanAddOn.IGNORE) {
            read.remove(Symbology.EAN_13);
            read.remove(Symbology.UPC_A);
        }
        return read;
    }

    /**
     * The symbols {@link ProfileLines} reads on lines across {@code boxes}, as hits with the two
     * ends of the middle line; null when there is no box or nothing it reads is asked for. With
     * {@code eight} the rows of {@link RetailEngine}, read where no line read, are read for EAN-8
     * as well.
     */
    static List<BarcodeHit> read(GrayU8 gray, List<LinearBand.Crop> boxes, Set<Symbology> read, boolean eight, boolean upcE) {
        if (read.isEmpty() && !eight && !upcE || boxes.isEmpty()) {
            return null;
        }
        List<ProfileLines.Quad> quads = new ArrayList<>(boxes.size());
        for (LinearBand.Crop box : boxes) {
            int w = box.width();
            int h = box.height();
            ImagePoint a = box.toSource().toSource(0, 0);
            ImagePoint b = box.toSource().toSource(w, 0);
            ImagePoint c = box.toSource().toSource(w, h);
            ImagePoint d = box.toSource().toSource(0, h);
            quads.add(new ProfileLines.Quad(a.x(), a.y(), b.x(), b.y(), c.x(), c.y(), d.x(), d.y()));
        }
        List<BarcodeHit> hits = new ArrayList<>();
        for (ProfileLines.Found found : ProfileLines.read(gray, quads, read)) {
            // As for every linear read: two points at least 30 pixels apart.
            if (Math.hypot(found.rightX() - found.leftX(), found.rightY() - found.leftY()) < 30) {
                continue;
            }
            int turned = boxes.get(found.box()).degrees();
            int degrees = !found.upsideDown() && turned == 0 ? -1 : Math.floorMod(turned + (found.upsideDown() ? 180 : 0), 360);
            hits.add(new BarcodeHit(found.text(), found.symbology(),
                    List.of(new ImagePoint(found.leftX(), found.leftY()), new ImagePoint(found.rightX(), found.rightY())),
                    degrees, 0.70, found.support() == 2 ? PAIR : found.profile(), null, "", found.details()));
        }
        // Where no line read: the rows of the retail engine, which follow up a box whose rows show guards,
        // and which read an EAN-8 beside the long symbols when one is asked for.
        if (hits.isEmpty() && (read.contains(Symbology.EAN_13) || read.contains(Symbology.UPC_A) || eight || upcE)) {
            RetailEngine.Seen seen = RetailEngine.look(gray, quads, eight, upcE);
            List<RetailEngine.Found> symbols = seen.symbols();
            if (eight) {
                for (RetailEngine.Found found : seen.shorts()) {
                    addRow(hits, boxes, found, found.text(), Symbology.EAN_8, SHORT_ROWS, SHORT_ROW_PAIR);
                }
            }
            if (upcE) {
                for (RetailEngine.Found found : seen.upcE()) {
                    addRow(hits, boxes, found, found.text(), Symbology.UPC_E, E_ROWS, E_ROW_PAIR);
                }
            }
            if (symbols.isEmpty()) {
                // A second look at the lines of the boxes that showed guards, from restored profiles the frame's pixels must confirm.
                for (ProfileLines.Found found : ProfileLines.recover(gray, quads, seen.strongest(), seen.signed(), read)) {
                    if (Math.hypot(found.rightX() - found.leftX(), found.rightY() - found.leftY()) < 30) {
                        continue;
                    }
                    int turned = boxes.get(found.box()).degrees();
                    int degrees = !found.upsideDown() && turned == 0 ? -1 : Math.floorMod(turned + (found.upsideDown() ? 180 : 0), 360);
                    hits.add(new BarcodeHit(found.text(), found.symbology(),
                            List.of(new ImagePoint(found.leftX(), found.leftY()), new ImagePoint(found.rightX(), found.rightY())),
                            degrees, 0.70, found.profile()));
                }
                // Then the boxes with most guards on sharpened crops.
                if (hits.isEmpty()) {
                    symbols = RetailEngine.restored(gray, quads, seen);
                }
            }
            for (RetailEngine.Found found : symbols) {
                boolean upcA = found.text().charAt(0) == '0' && read.contains(Symbology.UPC_A);
                if (upcA || read.contains(Symbology.EAN_13)) {
                    addRow(hits, boxes, found, upcA ? found.text().substring(1) : found.text(),
                            upcA ? Symbology.UPC_A : Symbology.EAN_13, ROWS, ROW_PAIR);
                }
            }
        }
        return hits;
    }

    private static void addRow(List<BarcodeHit> hits, List<LinearBand.Crop> boxes, RetailEngine.Found found,
                               String text, Symbology format, String rows, String pair) {
        double[] p = found.polygon();
        ImagePoint left = new ImagePoint((p[0] + p[6]) / 2, (p[1] + p[7]) / 2);
        ImagePoint right = new ImagePoint((p[2] + p[4]) / 2, (p[3] + p[5]) / 2);
        if (Math.hypot(right.x() - left.x(), right.y() - left.y()) < 30) {
            return;
        }
        int turned = boxes.get(found.box()).degrees();
        int degrees = !found.upsideDown() && turned == 0 ? -1 : Math.floorMod(turned + (found.upsideDown() ? 180 : 0), 360);
        hits.add(new BarcodeHit(text, format, List.of(left, right), degrees, 0.70, found.support() == 2 ? pair : rows));
    }
}
