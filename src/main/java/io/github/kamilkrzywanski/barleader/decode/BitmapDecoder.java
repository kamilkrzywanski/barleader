/*
 * Copyright 2016 Nu-book Inc.
 * Copyright 2016 ZXing authors
 * Copyright 2020 Axel Waggershauser
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.EanAddOn;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.SymbolDetails;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.BinaryBitmap;
import io.github.kamilkrzywanski.barleader.image.BlackMatrix;
import io.github.kamilkrzywanski.barleader.image.GrayLuminanceSource;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.image.PixelMap;
import io.github.kamilkrzywanski.barleader.locate.dm.MatrixReader;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * One decode pass over a luminance image. QR, Data Matrix, Aztec, and Micro QR are read by
 * {@link io.github.kamilkrzywanski.barleader.locate.dm.MatrixReader} from this attempt's own black matrix,
 * including that matrix inverted. Code 128 is read by {@link Code128Scanner},
 * Code 39 by {@link Code39Scanner}, Code 93 by {@link Code93Scanner}, ITF by {@link ItfScanner},
 * Codabar by {@link CodabarScanner}, PDF417 by {@link Pdf417ScanningDecoder}, EAN/UPC by
 * {@link UpcEanScanner}, and DataBar by {@link DataBarDecoder} and {@link DataBarExpandedReader}.
 * {@link BinaryBitmap} binarizes. A linear hit must repeat on a parallel strip. Matrix hits do not. Angled
 * bars can checksum as a short UPC-E on a single row, and that row is not a barcode.
 */
public final class BitmapDecoder {

    static final String COVERAGE = "original-coverage";
    static final String INK_GRID = "original-ink-grid";

    private static final double MIN_LINEAR_SPAN_SQ = 30.0 * 30.0;
    /** Pixels between the row a scanner accepted and the confirming strip. */
    private static final int PARALLEL_SHIFT = 4;
    /** Height of a horizontal confirming strip, or width of a vertical one. */
    private static final int PARALLEL_THICKNESS = 8;
    /** Quiet zone added beyond the decoded endpoints. EAN needs more than ten modules. */
    private static final int PARALLEL_MARGIN = 40;

    private BitmapDecoder() {
    }

    public static List<BarcodeHit> read(
            GrayU8 luma,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies,
            boolean binary,
            boolean findAll
    ) {
        return read(luma, toSource, attempt, rotationDegrees, confidence, symbologies, binary, findAll, EanAddOn.IGNORE);
    }

    /** {@link #read(GrayU8, PixelMap, String, int, double, Set, boolean, boolean)} with an EAN/UPC supplement mode. */
    public static List<BarcodeHit> read(
            GrayU8 luma,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies,
            boolean binary,
            boolean findAll,
            EanAddOn addOn
    ) {
        return read(luma, toSource, attempt, rotationDegrees, confidence, symbologies, binary, findAll, addOn, null);
    }

    /**
     * {@link #read(GrayU8, PixelMap, String, int, double, Set, boolean, boolean, EanAddOn)} with the
     * linear readers on the rows {@code linearRows} marks only, or on every row for null.
     */
    public static List<BarcodeHit> read(
            GrayU8 luma,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies,
            boolean binary,
            boolean findAll,
            EanAddOn addOn,
            boolean[] linearRows
    ) {
        if (luma.width < 2 || luma.height < 2) {
            return List.of();
        }
        return read(new GrayLuminanceSource(luma), toSource, attempt, rotationDegrees, confidence, symbologies, binary, findAll,
                addOn, linearRows, null, false);
    }

    public static List<BarcodeHit> read(
            GrayLuminanceSource source,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies,
            boolean binary,
            boolean findAll
    ) {
        return read(source, toSource, attempt, rotationDegrees, confidence, symbologies, binary, findAll, EanAddOn.IGNORE);
    }

    /** {@link #read(GrayLuminanceSource, PixelMap, String, int, double, Set, boolean, boolean)} with an EAN/UPC supplement mode. */
    public static List<BarcodeHit> read(
            GrayLuminanceSource source,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies,
            boolean binary,
            boolean findAll,
            EanAddOn addOn
    ) {
        return read(source, toSource, attempt, rotationDegrees, confidence, symbologies, binary, findAll, addOn, null, null, false);
    }

    /**
     * {@link #read(GrayLuminanceSource, PixelMap, String, int, double, Set, boolean, boolean, EanAddOn)}
     * with the matrix detectors handed to {@code runAll}, which runs them side by side, for an
     * attempt nothing else runs beside; null runs them one after another.
     */
    public static List<BarcodeHit> read(
            GrayLuminanceSource source,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies,
            boolean binary,
            boolean findAll,
            EanAddOn addOn,
            Consumer<List<Runnable>> runAll
    ) {
        return read(source, toSource, attempt, rotationDegrees, confidence, symbologies, binary, findAll, addOn, null, runAll, false);
    }

    /**
     * {@link #read(GrayLuminanceSource, PixelMap, String, int, double, Set, boolean, boolean, EanAddOn, Consumer)}
     * with the EAN/UPC reader first when {@code retailFirst} and not {@code findAll}: the matrix
     * detectors, PDF417 and the other row readers then run only when it reads nothing, and the attempt
     * returns an EAN or UPC before a matrix symbol the same pixels hold. The other readers keep their order.
     */
    public static List<BarcodeHit> read(
            GrayLuminanceSource source,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies,
            boolean binary,
            boolean findAll,
            EanAddOn addOn,
            Consumer<List<Runnable>> runAll,
            boolean retailFirst
    ) {
        return read(source, toSource, attempt, rotationDegrees, confidence, symbologies, binary, findAll, addOn, null, runAll,
                retailFirst && !findAll);
    }

    private static List<BarcodeHit> read(
            GrayLuminanceSource source,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies,
            boolean binary,
            boolean findAll,
            EanAddOn addOn,
            boolean[] linearRows,
            Consumer<List<Runnable>> runAll,
            boolean retailFirst
    ) {
        if ((!wantsOwned(symbologies) && !MatrixReader.wants(symbologies))
                || source.getWidth() < 2
                || source.getHeight() < 2) {
            return List.of();
        }
        BinaryBitmap owned = bitmap(source, binary).restrictRows(linearRows);
        if (runAll != null) {
            owned.sideBySide(runAll);
        }
        List<Supplier<List<BarcodeHit>>> byPriority = List.of(
                () -> matrixHits(owned, toSource, attempt, rotationDegrees, confidence, symbologies, findAll, runAll),
                () -> pdf417Hits(owned, toSource, attempt, rotationDegrees, confidence, symbologies, findAll),
                () -> microPdf417Hits(owned, toSource, attempt, rotationDegrees, confidence, symbologies),
                () -> eanHits(source, owned, toSource, attempt, rotationDegrees, confidence, symbologies, binary, addOn),
                () -> code39Hits(source, owned, toSource, attempt, rotationDegrees, confidence, symbologies),
                () -> code93Hits(source, owned, toSource, attempt, rotationDegrees, confidence, symbologies),
                () -> code128Hits(source, owned, toSource, attempt, rotationDegrees, confidence, symbologies),
                () -> itfHits(source, owned, toSource, attempt, rotationDegrees, confidence, symbologies),
                () -> codabarHits(source, owned, toSource, attempt, rotationDegrees, confidence, symbologies),
                () -> dataBarHits(owned, toSource, attempt, rotationDegrees, confidence, symbologies),
                () -> otherHits(owned, toSource, attempt, rotationDegrees, confidence, symbologies)
        );
        if (runAll != null) {
            return sideBySide(byPriority, source, toSource, attempt, rotationDegrees, confidence, symbologies, binary, findAll,
                    addOn, linearRows, runAll, retailFirst);
        }
        // Without findAll one attempt returns one symbol, so the readers after the first hit do not run.
        if (!findAll) {
            List<Supplier<List<BarcodeHit>>> order = byPriority;
            if (retailFirst) {
                order = new ArrayList<>(byPriority.size());
                order.add(byPriority.get(3));
                order.addAll(byPriority.subList(0, 3));
                order.addAll(byPriority.subList(4, byPriority.size()));
            }
            for (Supplier<List<BarcodeHit>> reader : order) {
                List<BarcodeHit> hits = reader.get();
                if (!hits.isEmpty()) {
                    return List.of(hits.get(0));
                }
            }
            return List.of();
        }
        List<BarcodeHit> all = new ArrayList<>();
        for (Supplier<List<BarcodeHit>> reader : byPriority) {
            all.addAll(reader.get());
        }
        return all;
    }

    /**
     * {@code byPriority} with its readers of the black matrix (QR and the other matrix codes, PDF417,
     * MicroPDF417) and its row readers (EAN/UPC to Codabar) side by side, the row readers on a bitmap
     * of their own, as a bitmap measures its rows for one thread. The row readers stop once the
     * others read, and the reads are taken in the order of {@code byPriority}, so the attempt returns
     * what it returns one after another; DataBar and the rest come after, on the attempt's bitmap.
     */
    private static List<BarcodeHit> sideBySide(
            List<Supplier<List<BarcodeHit>>> byPriority,
            GrayLuminanceSource source,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies,
            boolean binary,
            boolean findAll,
            EanAddOn addOn,
            boolean[] linearRows,
            Consumer<List<Runnable>> runAll,
            boolean retailFirst
    ) {
        BinaryBitmap rows = bitmap(source, binary).restrictRows(linearRows);
        List<Supplier<List<BarcodeHit>>> rowReaders = List.of(
                () -> eanHits(source, rows, toSource, attempt, rotationDegrees, confidence, symbologies, binary, addOn),
                () -> code39Hits(source, rows, toSource, attempt, rotationDegrees, confidence, symbologies),
                () -> code93Hits(source, rows, toSource, attempt, rotationDegrees, confidence, symbologies),
                () -> code128Hits(source, rows, toSource, attempt, rotationDegrees, confidence, symbologies),
                () -> itfHits(source, rows, toSource, attempt, rotationDegrees, confidence, symbologies),
                () -> codabarHits(source, rows, toSource, attempt, rotationDegrees, confidence, symbologies)
        );
        List<Supplier<List<BarcodeHit>>> matrixReaders = byPriority.subList(0, 3);
        List<List<BarcodeHit>> matrixRead = new ArrayList<>(3);
        List<List<BarcodeHit>> rowsRead = new ArrayList<>(rowReaders.size());
        java.util.concurrent.atomic.AtomicBoolean matrixFound = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicBoolean retailFound = new java.util.concurrent.atomic.AtomicBoolean();
        runAll.accept(List.of(
                () -> {
                    for (Supplier<List<BarcodeHit>> reader : matrixReaders) {
                        if (retailFirst && retailFound.get()) {
                            return;
                        }
                        List<BarcodeHit> hits = reader.get();
                        matrixRead.add(hits);
                        if (!findAll && !hits.isEmpty()) {
                            matrixFound.set(true);
                            return;
                        }
                    }
                },
                () -> {
                    for (Supplier<List<BarcodeHit>> reader : rowReaders) {
                        // with retailFirst the EAN/UPC reader, the first, runs whatever the matrix readers found
                        if ((!retailFirst || !rowsRead.isEmpty()) && matrixFound.get()) {
                            return;
                        }
                        List<BarcodeHit> hits = reader.get();
                        rowsRead.add(hits);
                        if (!findAll && !hits.isEmpty()) {
                            retailFound.set(rowsRead.size() == 1);
                            return;
                        }
                    }
                }));
        List<List<BarcodeHit>> read = new ArrayList<>();
        if (retailFirst) {
            read.addAll(rowsRead.subList(0, Math.min(1, rowsRead.size())));
            read.addAll(matrixRead);
            read.addAll(rowsRead.subList(Math.min(1, rowsRead.size()), rowsRead.size()));
        } else {
            read.addAll(matrixRead);
            read.addAll(rowsRead);
        }
        List<BarcodeHit> all = new ArrayList<>();
        for (List<BarcodeHit> hits : read) {
            if (!findAll && !hits.isEmpty()) {
                return List.of(hits.get(0));
            }
            all.addAll(hits);
        }
        for (Supplier<List<BarcodeHit>> reader : byPriority.subList(9, byPriority.size())) {
            List<BarcodeHit> hits = reader.get();
            if (!findAll && !hits.isEmpty()) {
                return List.of(hits.get(0));
            }
            all.addAll(hits);
        }
        return findAll ? all : List.of();
    }

    /**
     * QR, Data Matrix, Aztec, and Micro QR from this attempt's binarizer. The reader copies the
     * matrix before it inverts it, since the other readers share it. Matrix symbols skip the linear strip.
     */
    private static List<BarcodeHit> matrixHits(
            BinaryBitmap image,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies,
            boolean findAll,
            Consumer<List<Runnable>> runAll
    ) {
        if (!MatrixReader.wants(symbologies)) {
            return List.of();
        }
        BlackMatrix matrix = image.getBlackMatrix();
        if (matrix == null) {
            return List.of();
        }
        return MatrixReader.read(matrix, toSource, attempt, rotationDegrees, confidence, symbologies, findAll, runAll);
    }

    private static boolean wantsOwned(Set<Symbology> symbologies) {
        return wantsDataBar(symbologies)
                || symbologies.contains(Symbology.MAXICODE)
                || symbologies.contains(Symbology.TELEPEN)
                || symbologies.contains(Symbology.DX_FILM_EDGE)
                || symbologies.contains(Symbology.ROYAL_MAIL)
                || symbologies.contains(Symbology.JAPAN_POST)
                || symbologies.contains(Symbology.CODE_128)
                || symbologies.contains(Symbology.CODE_39)
                || symbologies.contains(Symbology.CODE_93)
                || symbologies.contains(Symbology.ITF)
                || symbologies.contains(Symbology.CODABAR)
                || symbologies.contains(Symbology.PDF_417)
                || symbologies.contains(Symbology.MICRO_PDF417)
                || wantsEan(symbologies);
    }

    private static boolean wantsEan(Set<Symbology> symbologies) {
        return symbologies.contains(Symbology.EAN_13)
                || symbologies.contains(Symbology.EAN_8)
                || symbologies.contains(Symbology.UPC_A)
                || symbologies.contains(Symbology.UPC_E);
    }

    /**
     * PDF417 uses this attempt's binarizer. A 90 degree search stays on the ladder.
     * The caller's symbology set is not modified.
     */
    private static List<BarcodeHit> pdf417Hits(
            BinaryBitmap image,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies,
            boolean findAll
    ) {
        if (!symbologies.contains(Symbology.PDF_417)) {
            return List.of();
        }
        BlackMatrix matrix = image.getBlackMatrix();
        if (matrix == null) {
            return List.of();
        }
        List<BarcodeHit> hits = new ArrayList<>();
        for (Pdf417ScanningDecoder.Found found : Pdf417ScanningDecoder.read(matrix, findAll)) {
            if (found.text() == null || found.text().isBlank()) {
                continue;
            }
            List<ImagePoint> corners = new ArrayList<>(found.corners().size());
            for (ImagePoint corner : found.corners()) {
                addCorner(corners, toSource.toSource(corner.x(), corner.y()));
            }
            hits.add(new BarcodeHit(
                    found.text(),
                    Symbology.PDF_417,
                    corners,
                    Math.floorMod(found.rotation() + rotationDegrees, 360),
                    confidence,
                    attempt,
                    found.bytes(),
                    "",
                    found.details()
            ));
        }
        return hits;
    }

    /**
     * UPC-A is an EAN-13 with a leading zero removed, and only when UPC-A was requested.
     * UPC-E stays eight digits. The hit has to repeat on a parallel strip decoded again
     * with the global histogram and the same requested set.
     */
    private static List<BarcodeHit> eanHits(
            GrayLuminanceSource source,
            BinaryBitmap image,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies,
            boolean binary,
            EanAddOn addOn
    ) {
        if (!wantsEan(symbologies)) {
            return List.of();
        }
        // A thresholded image is read as every image was, without the late reads of the scan.
        GridRead grid = !binary && "original-hybrid".equals(attempt) && addOn == EanAddOn.IGNORE
                ? sampledRetail(source, image, symbologies) : null;
        UpcEanScanner.Found found;
        if (grid != null) {
            found = grid.found();
        } else {
            found = UpcEanScanner.read(image, symbologies, addOn,
                    candidate -> eanCounts(source, image, toSource, attempt, symbologies, binary, candidate), !binary);
        }
        if (found == null) {
            return List.of();
        }
        List<ImagePoint> corners = new ArrayList<>(2);
        addCorner(corners, toSource.toSource(found.left(), found.row()));
        addCorner(corners, toSource.toSource(found.right(), found.row()));
        return List.of(new BarcodeHit(
                found.text(),
                found.symbology(),
                corners,
                linearOrientation(found.upsideDown(), rotationDegrees),
                confidence,
                grid != null && grid.attempt() != null ? grid.attempt() : attempt,
                null,
                found.addOn()
        ));
    }

    private record GridRead(UpcEanScanner.Found found, String attempt) {
    }

    // A hard sampled grid is meaningful only on unfiltered, nearly binary
    // pixels. Intermediate tones carry extra information for the subpixel reader.
    private static GridRead sampledRetail(GrayLuminanceSource source, BinaryBitmap image, Set<Symbology> formats) {
        int width = image.getWidth();
        int y = image.getHeight() / 2;
        if (width < 81 || width > 512 || y < 8) {
            return null;
        }
        var coverage = RetailCoverage.read(source, width, image.getHeight(), formats);
        if (coverage != null) {
            return new GridRead(coverage, COVERAGE);
        }
        int[] center = image.runs(y, false);
        if (center == null || center.length != 45 && center.length != 61) {
            return null;
        }
        if (center.length == 45 ? !formats.contains(Symbology.EAN_8)
                : !formats.contains(Symbology.EAN_13) && !formats.contains(Symbology.UPC_A)) {
            return null;
        }
        byte[] row = new byte[width];
        for (int line = y - 3; line <= y + 3; line += 3) {
            if (!java.util.Arrays.equals(center, image.runs(line, false))) {
                return null;
            }
            source.getRow(line, row);
            int min = 255, max = 0;
            for (byte sample : row) {
                min = Math.min(min, sample & 255);
                max = Math.max(max, sample & 255);
            }
            if (max - min < 80) {
                return null;
            }
            for (byte sample : row) {
                int value = sample & 255;
                if (value > min + 20 && value < max - 20) {
                    return null;
                }
            }
        }
        var sampled = UpcEanDecoder.sampled(center);
        if (sampled == null) {
            return null;
        }
        String text = sampled.text();
        Symbology type = text.length() == 8 ? Symbology.EAN_8 : Symbology.EAN_13;
        if (type == Symbology.EAN_13 && text.startsWith("0") && formats.contains(Symbology.UPC_A)) {
            type = Symbology.UPC_A;
            text = text.substring(1);
        }
        if (!formats.contains(type)) {
            return null;
        }
        var found = new UpcEanScanner.Found(type, text, center[0],
                width - center[center.length - 1] - 1, y, sampled.upsideDown(), "", 1, false);
        return new GridRead(found, sampled.expanded() ? INK_GRID : null);
    }

    /**
     * Whether the read of a row of {@link #eanHits} counts. On an image that is not thresholded a
     * refused read does not end the scan of the whole-pixel rows
     * ({@link UpcEanScanner#read(BinaryBitmap, Set, EanAddOn, java.util.function.Predicate, boolean)}),
     * and the rows that confirm a read are read from every guard, as the scan reads them.
     */
    private static boolean eanCounts(
            GrayLuminanceSource source,
            BinaryBitmap image,
            PixelMap toSource,
            String attempt,
            Set<Symbology> symbologies,
            boolean binary,
            UpcEanScanner.Found found
    ) {
        if (found.text() == null || found.text().isBlank()) {
            return false;
        }
        // A read the scan could not make before, behind a guard that did not hold or after a refused
        // row, counts only as an EAN-13 or UPC-A. A short code has few digits to check: with findAll
        // such reads of bar strips gave a UPC-E out of the left half of an EAN-13 on two BarBeR photos.
        if (found.late() && !fullRetail(found.symbology())) {
            return false;
        }
        // A short UPC-E or EAN-8 has to repeat on the parallel strip: one row of slanted bars can
        // checksum as one. A full EAN-13 or UPC-A may instead repeat on any other row of this
        // bitmap, which is zxing-cpp's two-line rule and keeps small blurred labels whose only
        // clean rows are far from the strip or right next to the first one. Not on a shrunken
        // image or a band crop: their neighbouring rows are near copies, and on the Arte-Lab
        // photos they repeated checksum-valid wrong codes such as 6328925005431.
        if (!confirmedEan(source, found, symbologies, !binary)
                && !(fullRetail(found.symbology())
                        && fullResolution(attempt)
                        && UpcEanScanner.seenOnAnotherRow(image, symbologies, found, !binary))) {
            return false;
        }
        // The first row that confirms can be a short glitch while the same bitmap's real bars
        // span a much taller run. Foto(726) hybrid returned 2094297032262 on rows 5 px apart
        // and the labeled 8023222032262 on a 54 px run of the same crop.
        if (stripCrop(attempt) && widerRival(image, found.text(), found.scale(), !binary)) {
            return false;
        }
        // On a shrunken frame a blurred EAN can read wrong on a row or two of whole-pixel edges
        // while its own text reads on more rows of quarter-pixel edges: Foto(763) halved gave
        // 9037172414831 on 2 rows and the labeled 051122414831 on 12. The text more rows agree
        // on wins, whichever scale found it. So it does, at any resolution, over a read the scan
        // could not make before: on KAIST's rec/3343929291218 five whole-pixel rows read
        // 1343822291218 behind a guard that did not hold, a wrong left half, and 26 rows of
        // quarter-pixel edges the label.
        if ((found.late() || !fullResolution(attempt)) && outvoted(image, found.text(), !binary)) {
            return false;
        }
        // A binary strip hit on one or two adjacent rows is a threshold glitch.
        // Four rows, or two rows at least 8 px apart, still required on a 48-row strip.
        // A taller crop may keep just two intact rows under glare.
        if (binary && stripCrop(attempt) && !separatedEanRows(image, found.text(), found.scale())) {
            return false;
        }
        List<ImagePoint> corners = new ArrayList<>(2);
        addCorner(corners, toSource.toSource(found.left(), found.row()));
        addCorner(corners, toSource.toSource(found.right(), found.row()));
        return plausibleLinear(corners);
    }

    /**
     * A hit has to repeat on the same parallel strip as the other linear symbologies,
     * decoded again with the global histogram.
     */
    private static List<BarcodeHit> code39Hits(
            GrayLuminanceSource source,
            BinaryBitmap image,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies
    ) {
        if (!symbologies.contains(Symbology.CODE_39)) {
            return List.of();
        }
        Code39Scanner.Found found = Code39Scanner.read(image);
        if (found == null || found.text() == null || found.text().isBlank()) {
            return List.of();
        }
        if (!confirmedCode39(source, found)) {
            return List.of();
        }
        List<ImagePoint> corners = new ArrayList<>(2);
        addCorner(corners, toSource.toSource(found.left(), found.row()));
        addCorner(corners, toSource.toSource(found.right(), found.row()));
        if (!plausibleLinear(corners)) {
            return List.of();
        }
        return List.of(new BarcodeHit(
                found.text(),
                Symbology.CODE_39,
                corners,
                linearOrientation(found.upsideDown(), rotationDegrees),
                confidence,
                attempt
        ));
    }

    /**
     * A hit has to repeat on the same parallel strip as the other linear symbologies,
     * decoded again with the global histogram. Code 93 is absent from the default set.
     */
    private static List<BarcodeHit> code93Hits(
            GrayLuminanceSource source,
            BinaryBitmap image,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies
    ) {
        if (!symbologies.contains(Symbology.CODE_93)) {
            return List.of();
        }
        Code93Scanner.Found found = Code93Scanner.read(image);
        if (found == null || found.text() == null || found.text().isBlank()) {
            return List.of();
        }
        if (!confirmedCode93(source, found)) {
            return List.of();
        }
        List<ImagePoint> corners = new ArrayList<>(2);
        addCorner(corners, toSource.toSource(found.left(), found.row()));
        addCorner(corners, toSource.toSource(found.right(), found.row()));
        if (!plausibleLinear(corners)) {
            return List.of();
        }
        return List.of(new BarcodeHit(
                found.text(),
                Symbology.CODE_93,
                corners,
                linearOrientation(found.upsideDown(), rotationDegrees),
                confidence,
                attempt
        ));
    }

    /**
     * A hit has to repeat on the same parallel strip as the other linear symbologies,
     * decoded again with the global histogram.
     */
    private static List<BarcodeHit> code128Hits(
            GrayLuminanceSource source,
            BinaryBitmap image,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies
    ) {
        if (!symbologies.contains(Symbology.CODE_128)) {
            return List.of();
        }
        Code128Scanner.Found found = Code128Scanner.read(image, candidate -> candidate.text() != null
                && !candidate.text().isBlank() && confirmedCode128(source, candidate));
        if (found == null) {
            return List.of();
        }
        List<ImagePoint> corners = new ArrayList<>(2);
        addCorner(corners, toSource.toSource(found.left(), found.row()));
        addCorner(corners, toSource.toSource(found.right(), found.row()));
        if (!plausibleLinear(corners)) {
            return List.of();
        }
        return List.of(new BarcodeHit(
                found.text(),
                Symbology.CODE_128,
                corners,
                linearOrientation(found.upsideDown(), rotationDegrees),
                confidence,
                attempt,
                null,
                "",
                SymbolDetails.of(found.identifier())
        ));
    }

    /**
     * A hit has to repeat on the same parallel strip as the other linear symbologies,
     * decoded again with the global histogram. ITF is absent from the default set.
     * The quiet-zone minimum inside the decoder stays 6 modules.
     */
    private static List<BarcodeHit> itfHits(
            GrayLuminanceSource source,
            BinaryBitmap image,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies
    ) {
        if (!symbologies.contains(Symbology.ITF)) {
            return List.of();
        }
        ItfScanner.Found found = ItfScanner.read(image);
        if (found == null || found.text() == null || found.text().isBlank()) {
            return List.of();
        }
        if (!confirmedItf(source, found)) {
            return List.of();
        }
        List<ImagePoint> corners = new ArrayList<>(2);
        addCorner(corners, toSource.toSource(found.left(), found.row()));
        addCorner(corners, toSource.toSource(found.right(), found.row()));
        if (!plausibleLinear(corners)) {
            return List.of();
        }
        return List.of(new BarcodeHit(
                found.text(),
                Symbology.ITF,
                corners,
                linearOrientation(found.upsideDown(), rotationDegrees),
                confidence,
                attempt
        ));
    }

    /**
     * Start and stop letters stay in the text. Codabar is absent from the default set.
     * A hit has to repeat on a parallel strip decoded again with the global histogram.
     */
    private static boolean wantsDataBar(Set<Symbology> symbologies) {
        return symbologies.contains(Symbology.DATABAR)
                || symbologies.contains(Symbology.DATABAR_LIMITED)
                || symbologies.contains(Symbology.DATABAR_EXPANDED);
    }

    /**
     * DataBar from every row of this attempt's black matrix. DataBar and DataBar Expanded only
     * accept a symbol whose pairs were seen on more than one row and whose checksum holds, which
     * is the confirmation the other linear readers get from a parallel strip. DataBar Limited is
     * one row with a checksum. The corners are zxing-cpp's estimate: the two ends of the line
     * through the symbol, or four corners for a stacked one.
     */
    private static List<BarcodeHit> dataBarHits(
            BinaryBitmap image,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies
    ) {
        if (!wantsDataBar(symbologies)) {
            return List.of();
        }
        BlackMatrix matrix = image.getBlackMatrix();
        if (matrix == null) {
            return List.of();
        }
        boolean[][] rows = matrix.toRows();
        List<BarcodeHit> hits = new ArrayList<>(1);
        int orientation = linearOrientation(false, rotationDegrees);
        if (symbologies.contains(Symbology.DATABAR)) {
            addDataBar(hits, DataBarDecoder.decodeLocated(rows), Symbology.DATABAR, toSource, matrix.width(), orientation, confidence,
                    attempt);
        }
        if (symbologies.contains(Symbology.DATABAR_EXPANDED)) {
            addDataBar(hits, DataBarExpandedReader.decodeLocated(rows), Symbology.DATABAR_EXPANDED, toSource,
                    matrix.width(), orientation, confidence, attempt);
        }
        if (symbologies.contains(Symbology.DATABAR_LIMITED)) {
            for (int y = 0; y < rows.length; y++) {
                DataBarDecoder.Located located = DataBarDecoder.decodeLimitedLocated(rows[y], y);
                if (located != null) {
                    addDataBar(hits, located, Symbology.DATABAR_LIMITED, toSource, matrix.width(), orientation, confidence,
                            attempt);
                    break;
                }
            }
        }
        return hits;
    }

    private static void addDataBar(
            List<BarcodeHit> hits,
            DataBarDecoder.Located located,
            Symbology symbology,
            PixelMap toSource,
            int width,
            int orientation,
            double confidence,
            String attempt
    ) {
        if (located == null || located.text() == null || located.text().isBlank()) {
            return;
        }
        // zxing-cpp ends a right pair two elements past its last bar, which can pass the image edge.
        List<ImagePoint> corners = new ArrayList<>(located.corners().size());
        for (ImagePoint corner : located.corners()) {
            double x = Math.max(0, Math.min(width - 1, corner.x()));
            addCorner(corners, toSource.toSource(x, corner.y()));
        }
        hits.add(new BarcodeHit(located.text(), symbology, corners, orientation, confidence, attempt));
    }

    private static List<BarcodeHit> codabarHits(
            GrayLuminanceSource source,
            BinaryBitmap image,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies
    ) {
        if (!symbologies.contains(Symbology.CODABAR)) {
            return List.of();
        }
        CodabarScanner.Found found = CodabarScanner.read(image);
        if (found == null || found.text() == null || found.text().isBlank()) {
            return List.of();
        }
        if (!confirmedCodabar(source, found)) {
            return List.of();
        }
        List<ImagePoint> corners = new ArrayList<>(2);
        addCorner(corners, toSource.toSource(found.left(), found.row()));
        addCorner(corners, toSource.toSource(found.right(), found.row()));
        if (!plausibleLinear(corners)) {
            return List.of();
        }
        return List.of(new BarcodeHit(
                found.text(),
                Symbology.CODABAR,
                corners,
                linearOrientation(found.upsideDown(), rotationDegrees),
                confidence,
                attempt
        ));
    }

    /** MicroPDF417 from this attempt's matrix, both ways round; the ladder turns the image for other angles. */
    private static List<BarcodeHit> microPdf417Hits(
            BinaryBitmap image,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies
    ) {
        if (!symbologies.contains(Symbology.MICRO_PDF417) || image == null) {
            return List.of();
        }
        BlackMatrix matrix = image.getBlackMatrix();
        if (matrix == null) {
            return List.of();
        }
        List<BarcodeHit> hits = new ArrayList<>();
        for (MicroPdf417Reader.Found found : MicroPdf417Reader.read(matrix)) {
            List<ImagePoint> corners = new ArrayList<>(found.corners().size());
            for (ImagePoint corner : found.corners()) {
                addCorner(corners, toSource.toSource(corner.x(), corner.y()));
            }
            hits.add(new BarcodeHit(found.text(), Symbology.MICRO_PDF417, corners, rotationDegrees, confidence, attempt, found.bytes(), "", found.details()));
        }
        return hits;
    }

    /**
     * MaxiCode from the whole matrix as a pure symbol, DX film edge from its rows, and Telepen
     * from rows walked out from the middle, confirmed on a second row. The decoders do not report
     * where the symbol is, so the corners are the attempt's whole image.
     */
    private static List<BarcodeHit> otherHits(
            BinaryBitmap image,
            PixelMap toSource,
            String attempt,
            int rotationDegrees,
            double confidence,
            Set<Symbology> symbologies
    ) {
        boolean maxi = symbologies.contains(Symbology.MAXICODE);
        boolean dx = symbologies.contains(Symbology.DX_FILM_EDGE);
        boolean telepen = symbologies.contains(Symbology.TELEPEN);
        boolean royalMail = symbologies.contains(Symbology.ROYAL_MAIL);
        boolean japanPost = symbologies.contains(Symbology.JAPAN_POST);
        if (!maxi && !dx && !telepen && !royalMail && !japanPost || image == null) {
            return List.of();
        }
        List<BarcodeHit> hits = new ArrayList<>();
        List<ImagePoint> corners = new ArrayList<>(4);
        addCorner(corners, toSource.toSource(0, 0));
        addCorner(corners, toSource.toSource(image.getWidth(), 0));
        addCorner(corners, toSource.toSource(image.getWidth(), image.getHeight()));
        addCorner(corners, toSource.toSource(0, image.getHeight()));
        if (maxi || dx) {
            BlackMatrix matrix = image.getBlackMatrix();
            if (matrix != null) {
                boolean[][] rows = matrix.toRows();
                if (maxi) {
                    MaxiCodeDecoder.Message message = MaxiCodeDecoder.read(rows);
                    if (message != null && !message.text.isEmpty()) {
                        hits.add(new BarcodeHit(message.text, Symbology.MAXICODE, corners, rotationDegrees, confidence, attempt,
                                null, "", message.details()));
                    }
                }
                if (dx) {
                    String text = DxFilmEdgeDecoder.decode(rows);
                    if (text != null && !text.isEmpty()) {
                        hits.add(new BarcodeHit(text, Symbology.DX_FILM_EDGE, corners, rotationDegrees, confidence, attempt));
                    }
                }
            }
        }
        if (royalMail || japanPost) {
            for (FourStateReader.Found found : FourStateReader.read(image.getBlackMatrix(), royalMail, japanPost)) {
                List<ImagePoint> outline = new ArrayList<>(4);
                for (ImagePoint corner : found.corners()) {
                    addCorner(outline, toSource.toSource(corner.x(), corner.y()));
                }
                Symbology symbology = found.kind() == FourStateReader.Kind.ROYAL_MAIL ? Symbology.ROYAL_MAIL : Symbology.JAPAN_POST;
                hits.add(new BarcodeHit(found.text(), symbology, outline, linearOrientation(found.upsideDown(), rotationDegrees), confidence, attempt));
            }
        }
        if (telepen) {
            int height = image.getHeight();
            int rowStep = Math.max(1, height >> 6);
            int middle = height / 2;
            String first = null;
            for (int step = 0; step < 2 * 64 + 2; step++) {
                int away = (step + 1) / 2;
                int y = middle + rowStep * ((step & 1) == 0 ? away : -away);
                if (y < 0 || y >= height) {
                    break;
                }
                for (boolean reversed : new boolean[]{false, true}) {
                    int[] runs = image.runs(y, reversed);
                    TelepenDecoder.Symbol symbol = runs == null ? null : TelepenDecoder.decode(runs);
                    if (symbol == null || symbol.text == null || symbol.text.isEmpty()) {
                        continue;
                    }
                    if (symbol.text.equals(first)) {
                        hits.add(new BarcodeHit(symbol.text, Symbology.TELEPEN, corners, linearOrientation(reversed, rotationDegrees), confidence, attempt,
                                null, "", SymbolDetails.of("]B" + symbol.modifier)));
                        return hits;
                    }
                    first = symbol.text;
                }
            }
        }
        return hits;
    }

    private static void addCorner(List<ImagePoint> corners, ImagePoint point) {
        if (point != null && Double.isFinite(point.x()) && Double.isFinite(point.y())) {
            corners.add(point);
        }
    }

    /** Upright on an unrotated attempt stays unknown. A reversed row is 180 degrees. */
    private static int linearOrientation(boolean upsideDown, int rotationDegrees) {
        if (!upsideDown && rotationDegrees == 0) {
            return -1;
        }
        return Math.floorMod((upsideDown ? 180 : 0) + rotationDegrees, 360);
    }

    /**
     * True when the hit is a short run and another text on this bitmap covers a taller one.
     * A hit that already spans 8 px stays: that is the same separation the binary gate accepts.
     * The rows are read at the {@code scale} of the hit.
     */
    private static boolean widerRival(BinaryBitmap image, String text, int scale, boolean everyGuard) {
        Map<String, int[]> support = new HashMap<>();
        for (int y = 0; y < image.getHeight(); y++) {
            int[] runs = image.runs(y, false, scale);
            if (runs == null) {
                continue;
            }
            noteEanRow(support, runs, y, everyGuard);
            noteEanRow(support, image.runs(y, true, scale), y, everyGuard);
        }
        String hitKey = eanKey(text);
        int[] hit = support.get(hitKey);
        if (hit == null) {
            return false;
        }
        int hitSpan = hit[2] - hit[1];
        if (hitSpan >= 8) {
            return false;
        }
        for (Map.Entry<String, int[]> entry : support.entrySet()) {
            if (entry.getKey().equals(hitKey)) {
                continue;
            }
            int span = entry.getValue()[2] - entry.getValue()[1];
            if (span >= 8) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether another EAN/UPC text reads on more rows of this bitmap than {@code text}, and on at
     * least two, counting the rows at whole and at quarter pixels and keeping each text's better
     * count. On the 16382 snapshot images this dropped only wrong reads from shrunken frames; at
     * full resolution it also dropped labeled ones.
     */
    private static boolean outvoted(BinaryBitmap image, String text, boolean everyGuard) {
        Map<String, Integer> best = eanRowSupport(image, everyGuard);
        String key = eanKey(text);
        int own = best.getOrDefault(key, 0);
        for (Map.Entry<String, Integer> entry : best.entrySet()) {
            if (!entry.getKey().equals(key) && entry.getValue() >= 2 && entry.getValue() > own) {
                return true;
            }
        }
        return false;
    }

    /**
     * The rows of the hybrid bitmap of {@code luma} that read each EAN/UPC text, as {@link #eanRowSupport(BinaryBitmap, boolean)}
     * counts them. A UPC-A and its EAN-13 with a leading zero are one key, the 12 digits.
     */
    public static Map<String, Integer> eanRowSupport(GrayU8 luma) {
        return eanRowSupport(bitmap(new GrayLuminanceSource(luma), false), true);
    }

    /** The key {@link #eanRowSupport(GrayU8)} counts {@code text} under. */
    public static String eanSupportKey(String text) {
        return eanKey(text);
    }

    /** Rows reading each EAN/UPC text at whole and at quarter pixels, each text's better count. */
    private static Map<String, Integer> eanRowSupport(BinaryBitmap image, boolean everyGuard) {
        Map<String, Integer> best = new HashMap<>();
        for (int scale : new int[]{1, 4}) {
            Map<String, int[]> support = new HashMap<>();
            for (int y = 0; y < image.getHeight(); y++) {
                int[] runs = image.runs(y, false, scale);
                if (runs == null) {
                    continue;
                }
                noteEanRow(support, runs, y, everyGuard);
                noteEanRow(support, image.runs(y, true, scale), y, everyGuard);
            }
            for (Map.Entry<String, int[]> entry : support.entrySet()) {
                best.merge(entry.getKey(), entry.getValue()[0], Math::max);
            }
        }
        return best;
    }

    /** {@code stats} is count, first row, last row. The same row in both directions counts once. */
    private static void noteEanRow(Map<String, int[]> support, int[] runs, int y, boolean everyGuard) {
        String span = spanText(runs, everyGuard);
        if (span == null) {
            return;
        }
        String key = eanKey(span);
        int[] stats = support.get(key);
        if (stats == null) {
            support.put(key, new int[]{1, y, y});
            return;
        }
        if (stats[2] == y) {
            return;
        }
        stats[0]++;
        stats[2] = y;
    }

    /** A leading-zero EAN-13 and the 12-digit UPC-A are one symbol. */
    private static String eanKey(String text) {
        if (text.length() == 13 && text.charAt(0) == '0') {
            return text.substring(1);
        }
        return text;
    }

    /** The rows are read at the {@code scale} of the hit, from their first guard: only a thresholded crop asks. */
    private static boolean separatedEanRows(BinaryBitmap image, String text, int scale) {
        int count = 0;
        int first = -1;
        for (int y = 0; y < image.getHeight(); y++) {
            int[] runs = image.runs(y, false, scale);
            if (runs == null) {
                continue;
            }
            if (!eanRowMatches(runs, text) && !eanRowMatches(image.runs(y, true, scale), text)) {
                continue;
            }
            count++;
            if (first < 0) {
                first = y;
            }
            if (count >= 4 || y - first >= 8) {
                return true;
            }
        }
        // A 48-row strip still needs four rows or an 8 px gap: that is where a
        // one-row threshold glitch repeats. A taller crop can keep only a couple of
        // intact rows when glare covers the rest (Dataset1/05102009191).
        return count >= 2 && image.getHeight() > 48;
    }

    private static boolean eanRowMatches(int[] runs, String text) {
        String span = spanText(runs, false);
        if (span == null) {
            return false;
        }
        if (span.equals(text)) {
            return true;
        }
        return text.length() == 12
                && span.length() == 13
                && span.charAt(0) == '0'
                && span.regionMatches(1, text, 0, 12);
    }

    private static String spanText(int[] runs, boolean everyGuard) {
        UpcEanDecoder.Span span = UpcEanDecoder.decodeSpan(runs, false, false, everyGuard);
        return span == null ? null : span.text();
    }


    private static boolean fullResolution(String attempt) {
        return !stripCrop(attempt) && !attempt.startsWith("downscale") && !attempt.equals("scale-0.5");
    }

    /**
     * A crop resampled along a strip of bars, by the band search or by {@code BarStrips}. Its
     * neighbouring rows are near copies, so a row of it confirms nothing that another row read.
     */
    private static boolean stripCrop(String attempt) {
        return attempt.startsWith("linear-band") || attempt.startsWith("bar-strip");
    }

    private static boolean fullRetail(Symbology symbology) {
        return symbology == Symbology.EAN_13 || symbology == Symbology.UPC_A;
    }

    private static boolean confirmedEan(GrayLuminanceSource source, UpcEanScanner.Found found, Set<Symbology> symbologies,
            boolean late) {
        boolean sawStrip = false;
        for (int shift : new int[]{PARALLEL_SHIFT, -PARALLEL_SHIFT}) {
            GrayLuminanceSource strip = parallelStrip(source, found.row(), found.left(), found.right(), shift, true);
            if (strip == null) {
                continue;
            }
            sawStrip = true;
            UpcEanScanner.Found again = UpcEanScanner.read(bitmap(strip, true), symbologies, EanAddOn.IGNORE, read -> true, late);
            if (again != null && found.symbology() == again.symbology() && found.text().equals(again.text())) {
                return true;
            }
        }
        return !sawStrip;
    }

    private static boolean confirmedCode39(GrayLuminanceSource source, Code39Scanner.Found found) {
        boolean sawStrip = false;
        for (int shift : new int[]{PARALLEL_SHIFT, -PARALLEL_SHIFT}) {
            GrayLuminanceSource strip = parallelStrip(source, found.row(), found.left(), found.right(), shift, true);
            if (strip == null) {
                continue;
            }
            sawStrip = true;
            Code39Scanner.Found again = Code39Scanner.read(bitmap(strip, true));
            if (again != null && found.text().equals(again.text())) {
                return true;
            }
        }
        return !sawStrip;
    }

    private static boolean confirmedCode93(GrayLuminanceSource source, Code93Scanner.Found found) {
        boolean sawStrip = false;
        for (int shift : new int[]{PARALLEL_SHIFT, -PARALLEL_SHIFT}) {
            GrayLuminanceSource strip = parallelStrip(source, found.row(), found.left(), found.right(), shift, true);
            if (strip == null) {
                continue;
            }
            sawStrip = true;
            Code93Scanner.Found again = Code93Scanner.read(bitmap(strip, true));
            if (again != null && found.text().equals(again.text())) {
                return true;
            }
        }
        return !sawStrip;
    }

    private static boolean confirmedItf(GrayLuminanceSource source, ItfScanner.Found found) {
        boolean sawStrip = false;
        for (int shift : new int[]{PARALLEL_SHIFT, -PARALLEL_SHIFT}) {
            GrayLuminanceSource strip = parallelStrip(source, found.row(), found.left(), found.right(), shift, true);
            if (strip == null) {
                continue;
            }
            sawStrip = true;
            ItfScanner.Found again = ItfScanner.read(bitmap(strip, true));
            if (again != null && found.text().equals(again.text())) {
                return true;
            }
        }
        return !sawStrip;
    }

    private static boolean confirmedCodabar(GrayLuminanceSource source, CodabarScanner.Found found) {
        boolean sawStrip = false;
        for (int shift : new int[]{PARALLEL_SHIFT, -PARALLEL_SHIFT}) {
            GrayLuminanceSource strip = parallelStrip(source, found.row(), found.left(), found.right(), shift, true);
            if (strip == null) {
                continue;
            }
            sawStrip = true;
            CodabarScanner.Found again = CodabarScanner.read(bitmap(strip, true));
            if (again != null && found.text().equals(again.text())) {
                return true;
            }
        }
        return !sawStrip;
    }

    private static boolean confirmedCode128(GrayLuminanceSource source, Code128Scanner.Found found) {
        boolean sawStrip = false;
        for (int shift : new int[]{PARALLEL_SHIFT, -PARALLEL_SHIFT}) {
            GrayLuminanceSource strip = parallelStrip(source, found.row(), found.left(), found.right(), shift, true);
            if (strip == null) {
                continue;
            }
            sawStrip = true;
            // A conflicting row in this strip need not be the only readable row.
            Code128Scanner.Found again = Code128Scanner.read(bitmap(strip, true),
                    next -> found.text().equals(next.text()) && found.identifier().equals(next.identifier()));
            if (again != null) {
                return true;
            }
        }
        return !sawStrip;
    }

    private static GrayLuminanceSource parallelStrip(
            GrayLuminanceSource source,
            int origin,
            int spanStart,
            int spanEnd,
            int shift,
            boolean horizontal
    ) {
        int crossStart = shift > 0 ? origin + shift : origin + shift - PARALLEL_THICKNESS;
        int alongStart = spanStart - PARALLEL_MARGIN;
        int alongEnd = spanEnd + PARALLEL_MARGIN;
        int left = horizontal ? alongStart : crossStart;
        int top = horizontal ? crossStart : alongStart;
        int width = horizontal ? alongEnd - alongStart : PARALLEL_THICKNESS;
        int height = horizontal ? PARALLEL_THICKNESS : alongEnd - alongStart;
        int[] box = clampBox(source.getWidth(), source.getHeight(), left, top, width, height);
        if (box == null) {
            return null;
        }
        int crossOrigin = horizontal ? box[1] : box[0];
        int crossLength = horizontal ? box[3] : box[2];
        if (crossOrigin <= origin && origin < crossOrigin + crossLength) {
            return null;
        }
        return source.crop(box[0], box[1], box[2], box[3]);
    }

    /** @return left, top, width, height, or null when the clamped box is thinner than a strip */
    private static int[] clampBox(int imageWidth, int imageHeight, int left, int top, int width, int height) {
        if (width <= 0 || height <= 0) {
            return null;
        }
        if (left < 0) {
            width += left;
            left = 0;
        }
        if (top < 0) {
            height += top;
            top = 0;
        }
        if (left >= imageWidth || top >= imageHeight) {
            return null;
        }
        if (left + width > imageWidth) {
            width = imageWidth - left;
        }
        if (top + height > imageHeight) {
            height = imageHeight - top;
        }
        if (width < PARALLEL_THICKNESS || height < PARALLEL_THICKNESS) {
            return null;
        }
        return new int[]{left, top, width, height};
    }

    private static boolean plausibleLinear(List<ImagePoint> corners) {
        if (corners.size() < 2) {
            return false;
        }
        double max = 0.0;
        for (int i = 0; i < corners.size(); i++) {
            for (int j = i + 1; j < corners.size(); j++) {
                double dx = corners.get(i).x() - corners.get(j).x();
                double dy = corners.get(i).y() - corners.get(j).y();
                max = Math.max(max, dx * dx + dy * dy);
            }
        }
        return max >= MIN_LINEAR_SPAN_SQ;
    }

    /**
     * Where {@code matrix} shows a PDF417 start or stop pattern along its rows or columns, which the
     * PDF417 detector begins from, as x and y ({@link Pdf417Detector#guards}).
     */
    public static List<int[]> pdf417Guards(BlackMatrix matrix) {
        return matrix == null ? List.of() : Pdf417Detector.guards(matrix);
    }

    private static BinaryBitmap bitmap(GrayLuminanceSource source, boolean binary) {
        return binary ? BinaryBitmap.global(source) : BinaryBitmap.hybrid(source);
    }

}
