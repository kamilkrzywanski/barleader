/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.AztecOptions;
import io.github.kamilkrzywanski.barleader.Barcode;
import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.BarcodeType;
import io.github.kamilkrzywanski.barleader.BarcodeWriter;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.WriteOptions;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Aztec Codes out of focus and on bent paper that the detector does not read: {@link AztecFit} reads them from the gray. */
class AztecFitTest {
    private static final String COMPACT = "https://example.com/an/aztec/code/out/of/focus?and=on&bent=paper";
    private static final String FULL = (COMPACT + "/").repeat(3);

    @Test
    void readsCodesOutOfFocus() {
        int byDetector = 0;
        for (String text : List.of(COMPACT, FULL)) {
            for (int degrees : new int[]{0, 17, 45, 100, 250}) {
                Photo photo = new Photo(code(text), 4, degrees).bend(0).defocus(0.7);
                byDetector += AztecDetector.read(photo.image).size();
                assertRead(photo, text, text.length() + " characters at " + degrees + "°");
            }
        }
        assertTrue(byDetector <= 3, "the detector reads " + byDetector + " of 10 itself: the test shows nothing");
    }

    @Test
    void readsCodesOnBentPaper() {
        int byDetector = 0;
        for (int degrees : new int[]{0, 30, 60, 135}) {
            Photo photo = new Photo(code(COMPACT), 4, degrees).bend(0.8).defocus(0.4);
            byDetector += AztecDetector.read(photo.image).size();
            assertRead(photo, COMPACT, "at " + degrees + "°");
        }
        assertEquals(0, byDetector);
    }

    /** A hundred and more modules a side from the nine of the bullseye. */
    @Test
    void readsLargeCodes() {
        Barcode code = BarcodeWriter.encode(BarcodeType.AZTEC, FULL, WriteOptions.defaults().aztec(AztecOptions.defaults().layers(22)));
        assertTrue(code.width() > 100);
        assertRead(new Photo(code, 4, 10).bend(0.6).defocus(0.4), FULL, code.width() + " modules");
    }

    /** The mirror image of a code, as through glass. */
    @Test
    void readsMirroredCodes() {
        GrayU8 image = new Photo(code(FULL), 4, 17).bend(0).defocus(0.6).image;
        GrayU8 mirrored = new GrayU8(image.width, image.height);
        for (int y = 0; y < image.height; y++) {
            for (int x = 0; x < image.width; x++) {
                mirrored.set(image.width - 1 - x, y, image.get(x, y));
            }
        }
        assertEquals(List.of(FULL), read(mirrored).stream().map(AztecDetector.Found::text).toList());
    }

    /** The reader takes the step by itself: one symbol without findAll, both of a photo with it. */
    @Test
    void theReaderReadsThem() {
        Photo photo = new Photo(code(COMPACT), 4, 17).bend(0).defocus(0.8);
        GrayU8 both = Photo.beside(photo.image, new Photo(code(FULL), 4, 100).bend(0).defocus(0.8).image);
        for (ReadOptions options : List.of(ReadOptions.fast(), ReadOptions.aggressive())) {
            assertEquals(1, read(both, options).size());
            assertEquals(List.of(COMPACT, FULL), read(both, options.findAll(true)).stream().map(BarcodeHit::text).sorted().toList());
        }
        assertEquals(List.of("aztec-fit"), read(photo.image, ReadOptions.fast()).stream().map(BarcodeHit::attempt).toList());
    }

    /** A symbol already read is left alone. */
    @Test
    void leavesOutWhatIsRead() {
        Photo photo = new Photo(code(COMPACT), 4, 17).bend(0).defocus(0.5);
        List<AztecDetector.Found> found = read(photo.image);
        assertEquals(1, found.size());
        assertEquals(List.of(), AztecFit.read(photo.image, TraceMatrix.of(photo.image), List.of(found.get(0).corners()), true));
    }

    @Test
    void readsNothingInNoiseAroundABullseye() {
        Random random = new Random(7);
        GrayU8 image = new GrayU8(400, 300);
        for (int y = 0; y < 300; y++) {
            for (int x = 0; x < 400; x++) {
                int ring = Math.max(Math.abs(x / 6 - 33), Math.abs(y / 6 - 25));
                boolean dark = ring <= 4 ? ring % 2 == 0 : new Random(x / 6 * 1000L + y / 6).nextInt(97) % 2 == 0;
                image.set(x, y, (dark ? 30 : 220) + random.nextInt(8));
            }
        }
        assertTrue(!TraceMatrix.of(image).centres().isEmpty());
        assertEquals(List.of(), read(image));
        assertEquals(List.of(), read(new GrayU8(400, 300)));
        assertEquals(List.of(), read(new GrayU8(3, 2)));
    }

    private static List<AztecDetector.Found> read(GrayU8 image) {
        return AztecFit.read(image, TraceMatrix.of(image), List.of(), true);
    }

    private static List<BarcodeHit> read(GrayU8 image, ReadOptions options) {
        return BarcodeReader.sequential().read(image.data, image.width, image.height, options.timeBudgetMillis(Long.MAX_VALUE));
    }

    private static Barcode code(String text) {
        return BarcodeWriter.encode(BarcodeType.AZTEC, text);
    }

    private static void assertRead(Photo photo, String text, String what) {
        List<AztecDetector.Found> found = read(photo.image);
        assertEquals(List.of(text), found.stream().map(AztecDetector.Found::text).toList(), what);
        List<ImagePoint> corners = found.get(0).corners();
        double[][] expected = {photo.pixel(0, 0), photo.pixel(photo.width, 0), photo.pixel(photo.width, photo.height), photo.pixel(0, photo.height)};
        for (int i = 0; i < 4; i++) {
            double off = Math.hypot(corners.get(i).x() - expected[i][0], corners.get(i).y() - expected[i][1]);
            assertTrue(off < 2 * photo.module, what + ": corner " + i + " is " + off + " pixels off");
        }
    }
}
