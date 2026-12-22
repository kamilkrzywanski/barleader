/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.decode.BitmapDecoder;
import io.github.kamilkrzywanski.barleader.image.BinaryBitmap;
import io.github.kamilkrzywanski.barleader.image.BlackMatrix;
import io.github.kamilkrzywanski.barleader.image.Geometry;
import io.github.kamilkrzywanski.barleader.image.GrayLuminanceSource;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.image.Transformed;
import io.github.kamilkrzywanski.barleader.locate.dm.TraceMatrix;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/** Finder signs for gating variants and deciding whether a frame has been covered. */
record MatrixEvidence(boolean collected, boolean qrEvidence, boolean aztecEvidence,
                      List<Ring> qrRings, List<Ring> aztecRings, List<Guard> pdf417Guards) {
    static final MatrixEvidence UNCOLLECTED = new MatrixEvidence(false, false, false, List.of(), List.of(), List.of());

    MatrixEvidence {
        qrRings = List.copyOf(qrRings);
        aztecRings = List.copyOf(aztecRings);
        pdf417Guards = List.copyOf(pdf417Guards);
    }

    /** Only rings that pass the coverage filter. Variant gating counts every finder. */
    record Ring(double x, double y, double size) {
        Ring(double[] sign) {
            this(sign[0], sign[1], sign[2]);
        }
    }

    /** A PDF417 start or stop pattern in frame coordinates. */
    record Guard(int x, int y) {}

    /**
     * Whether the frame shows what the QR and Micro QR detectors, or the Aztec detector, start
     * from: a finder ring, or a bullseye centre, in either polarity, on the hybrid matrix of the
     * frame, on the matrix of the traces, or for QR on the frame halved or quartered. Of the 143
     * snapshot photos whose QR code a variant read every one shows a ring there, and the one Aztec
     * a variant read shows a centre; of 300 KAIST photos without a barcode 21 show a ring and 52 a
     * centre. A variant reads those symbologies only when the frame shows them.
     */
    static MatrixEvidence collect(GrayU8 gray, ReadOptions options, Set<Symbology> symbologies, Fanout fanout,
                                  Supplier<TraceMatrix> trace, Supplier<Transformed> halfFrame,
                                  Once<BlackMatrix> whole) {
        boolean qr = symbologies.contains(Symbology.QR_CODE) || symbologies.contains(Symbology.MICRO_QR)
                || symbologies.contains(Symbology.RMQR);
        boolean aztec = symbologies.contains(Symbology.AZTEC);
        boolean pdf417 = symbologies.contains(Symbology.PDF_417);
        // Each job fills its own fields. Publish the result only after runAll joins all three.
        class Findings {
            boolean qrEvidence;
            boolean aztecEvidence;
            List<Ring> qrRings = List.of();
            List<Ring> aztecRings = List.of();
            List<Guard> guards = List.of();
        }
        Findings found = new Findings();
        // Cheapest first: the traces read their matrix anyway, a quarter frame is small, and the
        // hybrid matrix of the frame and of the halved frame are built only when still needed.
        // The signs of QR, Aztec and PDF417 are found side by side; each is built once.
        Once<TraceMatrix> frameTrace = new Once<>(trace);
        List<Runnable> signs = new ArrayList<>(3);
        if (qr) {
            signs.add(() -> {
                List<double[]> at = frameTrace.get().qrFinders();
                if (at.isEmpty() && Math.min(gray.width, gray.height) >= 1400) {
                    GrayU8 quarter = Geometry.boxDownscaled(gray, 4).image();
                    at = scaled(TraceMatrix.qrFinders(BinaryBitmap.hybrid(new GrayLuminanceSource(quarter)).getBlackMatrix()), 4);
                }
                if (at.isEmpty()) {
                    at = TraceMatrix.qrFinders(whole.get());
                }
                if (at.isEmpty() && Math.min(gray.width, gray.height) >= 800) {
                    Transformed half = halfFrame.get();
                    at = scaled(TraceMatrix.qrFinders(BinaryBitmap.hybrid(new GrayLuminanceSource(half.image())).getBlackMatrix()), 2);
                }
                found.qrRings = squaresOrPairs(at);
                found.qrEvidence = !at.isEmpty();
            });
        }
        if (aztec) {
            signs.add(() -> {
                List<double[]> at = frameTrace.get().aztecCentres();
                List<Ring> square = squares(at);
                // Fast mode that stops at its first hit asks only whether there is a centre at all.
                if (square.isEmpty() && (at.isEmpty() || options.findAll() || options.mode() == DecodeMode.AGGRESSIVE)) {
                    List<double[]> hybrid = TraceMatrix.aztecCentres(whole.get());
                    at = at.isEmpty() ? hybrid : at;
                    square = squares(hybrid);
                }
                found.aztecRings = square;
                found.aztecEvidence = !at.isEmpty();
            });
        }
        if (pdf417) {
            signs.add(() -> {
                List<int[]> points = BitmapDecoder.pdf417Guards(whole.get());
                List<Guard> guards = new ArrayList<>(points.size());
                for (int[] point : points) {
                    guards.add(new Guard(point[0], point[1]));
                }
                found.guards = guards;
            });
        }
        fanout.runAll(signs);
        return new MatrixEvidence(true, found.qrEvidence, found.aztecEvidence,
                found.qrRings, found.aztecRings, found.guards);
    }

    /** The rings or bullseyes of {@code signs} a square fits. */
    private static List<Ring> squares(List<double[]> signs) {
        List<Ring> out = new ArrayList<>();
        for (double[] sign : signs) {
            if (sign[3] == 1) {
                out.add(new Ring(sign));
            }
        }
        return out;
    }

    /**
     * The QR finder rings of {@code rings} that the stop rule asks a read for: those a square fits,
     * and those with another of about their size as near as the finders of one symbol lie, as blur and glare
     * round the rings of a whole symbol. Of 1,282 images of our sets with a ring under no read 448 keep one,
     * and 27 of 2,592 QR codes read have none left.
     */
    private static List<Ring> squaresOrPairs(List<double[]> rings) {
        List<Ring> out = new ArrayList<>();
        for (double[] ring : rings) {
            boolean kept = ring[3] == 1;
            for (int i = 0; i < rings.size() && !kept; i++) {
                double[] other = rings.get(i);
                double apart = Math.hypot(ring[0] - other[0], ring[1] - other[1]) / ring[2];
                kept = other[2] > 0.6 * ring[2] && other[2] < 1.6 * ring[2] && apart > 1.2 && apart < 25;
            }
            if (kept) {
                out.add(new Ring(ring));
            }
        }
        return out;
    }

    /** {@code points} of an image {@code factor} times smaller, in the frame's pixels. */
    private static List<double[]> scaled(List<double[]> points, int factor) {
        List<double[]> out = new ArrayList<>(points.size());
        for (double[] p : points) {
            out.add(new double[]{p[0] * factor, p[1] * factor, p[2] * factor, p[3]});
        }
        return out;
    }
}
