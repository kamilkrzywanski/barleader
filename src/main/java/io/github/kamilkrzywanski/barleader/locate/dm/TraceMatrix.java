/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.image.BlackMatrix;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Bits;
import io.github.kamilkrzywanski.barleader.locate.dm.QrConcentric.Ring;

import java.util.ArrayList;
import java.util.List;

/**
 * The local-average matrix of zxing-cpp that the QR, Micro QR, Aztec and Data Matrix traces of one
 * frame read, built once for all four: none of them writes to it. It also tells whether a frame
 * shows what those detectors start from, a QR finder ring or an Aztec bullseye, in either polarity,
 * which {@link #qrFinders(BlackMatrix)} and {@link #aztecCentres(BlackMatrix)} tell for any black matrix.
 */
public final class TraceMatrix {
    final Bits bits;
    private final int width;
    private final int height;
    /** The QR finder patterns and the Aztec centres of {@link #bits}, found once for the signs and the traces. */
    private List<Ring> rings;
    private List<Ring> centres;

    private TraceMatrix(Bits bits, int width, int height) {
        this.bits = bits;
        this.width = width;
        this.height = height;
    }

    public static TraceMatrix of(GrayU8 gray) {
        return new TraceMatrix(DmBinarizer.blackMatrix(gray), gray.width, gray.height);
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    /**
     * The QR finder rings the finder search finds on this matrix as it is, or else inverted, each as x, y
     * and size in its pixels and 1 when a square fits it, else 0: empty when it finds none.
     */
    public List<double[]> qrFinders() {
        return bits == null ? List.of() : points(rings(), bits, b -> QrDetector.findFinderPatterns(b, true), 2);
    }

    /** The Aztec bullseye centres the detector finds on this matrix, as {@link #qrFinders()} gives the rings. */
    public List<double[]> aztecCentres() {
        return bits == null ? List.of() : points(centres(), bits, AztecDetector::findCenters, 3);
    }

    /** The QR finder patterns of the matrix as it is, which the signs, the QR and the Micro QR trace all look for. */
    private synchronized List<Ring> rings() {
        if (rings == null) {
            rings = bits == null ? List.of() : QrDetector.findFinderPatterns(bits, true);
        }
        return rings;
    }

    /** The Aztec centres of the matrix as it is, which the sign and the Aztec trace both look for. */
    private synchronized List<Ring> centres() {
        if (centres == null) {
            centres = bits == null ? List.of() : AztecDetector.findCenters(bits);
        }
        return centres;
    }

    /** Whether the matrix is there and at least {@code side} modules each way, as the detectors ask. */
    private boolean atLeast(int side) {
        return bits != null && bits.width >= side && bits.height >= side;
    }

    /** {@link #qrFinders()} of {@code matrix}, which stays as it is. */
    public static List<double[]> qrFinders(BlackMatrix matrix) {
        if (matrix == null || matrix.width() < 3 || matrix.height() < 3) {
            return List.of();
        }
        Bits bits = Bits.of(matrix);
        return points(QrDetector.findFinderPatterns(bits, true), bits, b -> QrDetector.findFinderPatterns(b, true), 2);
    }

    /** {@link #aztecCentres()} of {@code matrix}, which stays as it is. */
    public static List<double[]> aztecCentres(BlackMatrix matrix) {
        if (matrix == null || matrix.width() < 11 || matrix.height() < 11) {
            return List.of();
        }
        Bits bits = Bits.of(matrix);
        return points(AztecDetector.findCenters(bits), bits, AztecDetector::findCenters, 3);
    }

    /**
     * {@code found} on {@code bits}, or else what {@code find} finds on them inverted, as x, y, size and
     * whether squares fit edge {@code edge} of the ring and the next, 1 or 0, as the detectors fit them
     * before they read a symbol. Of the rings the finder search found on our sets a square fits 95% of those
     * of a QR code that was read and 8% of the others; of the Aztec centres 110 of 122 and 83 of 708,000.
     */
    private static List<double[]> points(List<Ring> found, Bits bits, java.util.function.Function<Bits, List<Ring>> find, int edge) {
        Bits on = bits;
        if (found.isEmpty()) {
            on = bits.copy();
            on.flipAll();
            found = find.apply(on);
        }
        List<double[]> out = new ArrayList<>(found.size());
        for (Ring ring : found) {
            boolean square = QrConcentric.corners(on, ring.x, ring.y, (int) ring.size, edge) != null;
            out.add(new double[]{ring.x, ring.y, ring.size, square ? 1 : 0});
        }
        return out;
    }

    /** What {@link QrPure} reads on {@code gray}, whose matrix this is, without building it again. */
    public QrDetector.Found qrPure(GrayU8 gray) {
        return QrPure.read(gray, bits);
    }

    /** The QR codes of the trace, as {@link QrDetector#read(GrayU8)} reads them. */
    public List<QrDetector.Found> qr() {
        // The QR detector sorts the patterns it is given: it gets its own list.
        return width < 3 || height < 3 || !atLeast(3) ? List.of() : QrDetector.read(bits, new ArrayList<>(rings()), true);
    }

    /** The Micro QR codes, as {@link MicroQrDetector#read(GrayU8)} reads them. */
    public List<MicroQrDetector.Found> microQr() {
        return width < 11 || height < 11 || !atLeast(11) ? List.of() : MicroQrDetector.read(bits, new ArrayList<>(rings()));
    }

    /** The Aztec codes, as {@link AztecDetector#read(GrayU8)} reads them. */
    public List<AztecDetector.Found> aztec() {
        return width < 11 || height < 11 || !atLeast(11) ? List.of() : AztecDetector.read(bits, centres());
    }

    /**
     * The Data Matrix symbols, as {@link DataMatrixDetector#read(GrayU8)} reads them, with the directions
     * of the edge trace side by side when {@code runAll} is not null.
     */
    public List<DataMatrixDetector.Found> dataMatrix(java.util.function.Consumer<List<Runnable>> runAll) {
        return DataMatrixDetector.read(bits, runAll);
    }
}
