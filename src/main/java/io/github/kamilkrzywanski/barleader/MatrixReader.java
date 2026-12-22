/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.BoxMean;
import io.github.kamilkrzywanski.barleader.image.Geometry;
import io.github.kamilkrzywanski.barleader.image.GrayImages;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.image.PixelMap;
import io.github.kamilkrzywanski.barleader.image.Transformed;
import io.github.kamilkrzywanski.barleader.locate.dm.AztecDetector;
import io.github.kamilkrzywanski.barleader.locate.dm.AztecFit;
import io.github.kamilkrzywanski.barleader.locate.dm.DataMatrixDetector;
import io.github.kamilkrzywanski.barleader.locate.dm.DmFit;
import io.github.kamilkrzywanski.barleader.locate.dm.MicroQrDetector;
import io.github.kamilkrzywanski.barleader.locate.dm.QrDetector;
import io.github.kamilkrzywanski.barleader.locate.dm.QrFit;
import io.github.kamilkrzywanski.barleader.locate.dm.TraceMatrix;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Read matrix symbols from traces or gray profiles and map detector results to hits. */
final class MatrixReader {
    private MatrixReader() {
    }

    /** The QR codes the trace reads on {@code gray} halved. */
    static List<BarcodeHit> halvedQrTrace(GrayU8 gray) {
        Transformed half = Geometry.boxDownscaled(gray, 2);
        List<BarcodeHit> read = new ArrayList<>();
        for (QrDetector.Found hit : TraceMatrix.of(half.image()).qr()) {
            List<ImagePoint> corners = new ArrayList<>(4);
            for (ImagePoint corner : hit.corners()) {
                corners.add(half.toSource().toSource(corner.x(), corner.y()));
            }
            read.add(new BarcodeHit(hit.text(), Symbology.QR_CODE, corners, hit.orientationDegrees(), 0.84, "qr-trace-2", hit.bytes(), "", hit.details()));
        }
        return read;
    }

    /** Sharpen the finder edges in both directions. Smooth first on the contrast-stretched retry. */
    static List<BarcodeHit> fitPatch(GrayU8 crop, Set<Symbology> formats, boolean smooth, BooleanSupplier expired) {
        GrayU8 input = smooth ? smooth(crop) : crop;
        List<BarcodeHit> found = fitSharpened(sharpen(input, 3, smooth ? 2 : 3), formats, expired);
        if (!found.isEmpty() || !smooth || expired.getAsBoolean()) {
            return found;
        }
        // Broad blur can merge the finder rings even after contrast stretching.
        // Reuse the smoothed patch and try a wider mask only after both fits miss.
        return fitSharpened(sharpen(input, 4, 4), formats, expired);
    }

    private static List<BarcodeHit> fitSharpened(GrayU8 sharp, Set<Symbology> formats, BooleanSupplier expired) {
        TraceMatrix matrix = TraceMatrix.of(sharp);
        if (formats.contains(Symbology.QR_CODE) && !expired.getAsBoolean()) {
            List<BarcodeHit> qr = qrFit(sharp, matrix, List.of(), true);
            if (!qr.isEmpty()) {
                return qr;
            }
        }
        return formats.contains(Symbology.AZTEC) && !expired.getAsBoolean()
                ? aztecFit(sharp, matrix, List.of(), true) : List.of();
    }

    static GrayU8 smooth(GrayU8 gray) {
        GrayU8 smooth = new GrayU8(gray.width, gray.height);
        BoxMean.mean(gray, smooth, 1);
        return smooth;
    }

    static GrayU8 sharpen(GrayU8 input, int radius, int amount) {
        GrayU8 sharp = new GrayU8(input.width, input.height);
        BoxMean.mean(input, sharp, radius);
        for (int y = 0; y < input.height; y++) {
            for (int x = 0; x < input.width; x++) {
                int value = input.get(x, y);
                int edge = value - sharp.get(x, y);
                sharp.set(x, y, Math.max(0, Math.min(255, value + amount * edge)));
            }
        }
        return sharp;
    }

    static List<BarcodeHit> dmFit(GrayU8 gray, List<BarcodeHit> before, boolean findAll) {
        List<BarcodeHit> read = new ArrayList<>();
        for (DataMatrixDetector.Found hit : DmFit.read(gray, outlines(before), findAll)) {
            read.add(new BarcodeHit(hit.text(), Symbology.DATA_MATRIX, hit.corners(), hit.orientationDegrees(), 0.82, "dm-fit", hit.bytes(), "", hit.details()));
        }
        return read;
    }

    static List<BarcodeHit> aztecFit(GrayU8 gray, TraceMatrix matrix, List<BarcodeHit> before, boolean findAll) {
        return aztecFit(gray, matrix, before, findAll, "aztec-fit");
    }

    static List<BarcodeHit> aztecFit(GrayU8 gray, TraceMatrix matrix, List<BarcodeHit> before, boolean findAll, String attempt) {
        List<BarcodeHit> read = new ArrayList<>();
        for (AztecDetector.Found hit : AztecFit.read(gray, matrix, outlines(before), findAll)) {
            read.add(new BarcodeHit(hit.text(), Symbology.AZTEC, hit.corners(), hit.orientationDegrees(), 0.83, attempt, hit.bytes(), "", hit.details()));
        }
        return read;
    }

    static List<BarcodeHit> qrFit(GrayU8 gray, TraceMatrix matrix, List<BarcodeHit> before, boolean findAll) {
        List<BarcodeHit> read = new ArrayList<>();
        for (QrDetector.Found hit : QrFit.read(gray, matrix, outlines(before), findAll)) {
            read.add(new BarcodeHit(hit.text(), Symbology.QR_CODE, hit.corners(), hit.orientationDegrees(), 0.83, "qr-fit", hit.bytes(), "", hit.details()));
        }
        return read;
    }

    /** The corners of those hits that have an area. */
    private static List<List<ImagePoint>> outlines(List<BarcodeHit> hits) {
        List<List<ImagePoint>> corners = new ArrayList<>();
        for (BarcodeHit hit : hits) {
            if (hit.corners().size() > 2) {
                corners.add(hit.corners());
            }
        }
        return corners;
    }

    /** What the QR trace reads on {@code gray}, whose trace matrix is {@code matrix}; its second look, at the median of the frame, only with {@code median}. */
    static List<BarcodeHit> qrTrace(GrayU8 gray, TraceMatrix matrix, Consumer<List<Runnable>> within,
            boolean median) {
        List<QrDetector.Found> found;
        if (within == null) {
            found = matrix.qr();
            // Raw local-average misses salt-and-pepper the same way zxing-cpp 3.1.1 does.
            // The median is a second look inside this attempt, not a looser finder threshold.
            if (found.isEmpty() && median) {
                found = QrDetector.read(GrayImages.median3(gray));
            }
            // An upright symbol that fills the image reads without its finders, which BoofCV's
            // pathological samples cut, dot and pierce (QrPure).
            if (found.isEmpty()) {
                QrDetector.Found pure = matrix.qrPure(gray);
                if (pure != null) {
                    found = List.of(pure);
                }
            }
        } else {
            // The three looks side by side, the first that finds a symbol counting, as one after another.
            Object[] looks = new Object[3];
            within.accept(List.of(
                    () -> looks[0] = matrix.qr(),
                    () -> looks[1] = median ? QrDetector.read(GrayImages.median3(gray)) : List.of(),
                    () -> looks[2] = matrix.qrPure(gray)));
            @SuppressWarnings("unchecked")
            List<QrDetector.Found> asItIs = (List<QrDetector.Found>) looks[0];
            @SuppressWarnings("unchecked")
            List<QrDetector.Found> smoothed = (List<QrDetector.Found>) looks[1];
            QrDetector.Found pure = (QrDetector.Found) looks[2];
            found = !asItIs.isEmpty() ? asItIs : !smoothed.isEmpty() ? smoothed : pure != null ? List.of(pure) : List.of();
        }
        List<BarcodeHit> read = new ArrayList<>(found.size());
        for (QrDetector.Found hit : found) {
            read.add(new BarcodeHit(hit.text(), Symbology.QR_CODE, frameCorners(hit.corners()), hit.orientationDegrees(), 0.85,
                    "qr-trace", hit.bytes(), "", hit.details()));
        }
        return read;
    }

    static List<BarcodeHit> microQrTrace(TraceMatrix matrix) {
        List<BarcodeHit> read = new ArrayList<>();
        for (MicroQrDetector.Found found : matrix.microQr()) {
            read.add(new BarcodeHit(found.text(), Symbology.MICRO_QR, frameCorners(found.corners()), found.orientationDegrees(),
                    0.85, "mqr-trace", found.bytes(), "", found.details()));
        }
        return read;
    }

    static List<BarcodeHit> aztecTrace(TraceMatrix matrix) {
        List<BarcodeHit> read = new ArrayList<>();
        for (AztecDetector.Found found : matrix.aztec()) {
            read.add(new BarcodeHit(found.text(), Symbology.AZTEC, frameCorners(found.corners()), found.orientationDegrees(),
                    0.85, "aztec-trace", found.bytes(), "", found.details()));
        }
        return read;
    }

    static List<BarcodeHit> dataMatrixTrace(TraceMatrix matrix, Consumer<List<Runnable>> within) {
        List<BarcodeHit> read = new ArrayList<>();
        for (DataMatrixDetector.Found found : matrix.dataMatrix(within)) {
            read.add(new BarcodeHit(found.text(), Symbology.DATA_MATRIX, frameCorners(found.corners()), found.orientationDegrees(),
                    0.85, "dm-trace", found.bytes(), "", found.details()));
        }
        return read;
    }

    /** The corners of a trace, which reads the frame itself. */
    private static List<ImagePoint> frameCorners(List<ImagePoint> corners) {
        List<ImagePoint> mapped = new ArrayList<>(corners.size());
        for (ImagePoint corner : corners) {
            mapped.add(PixelMap.IDENTITY.toSource(corner.x(), corner.y()));
        }
        return mapped;
    }
}
