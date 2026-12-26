/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.Barcode;
import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.BarcodeType;
import io.github.kamilkrzywanski.barleader.BarcodeWriter;
import io.github.kamilkrzywanski.barleader.DataMatrixShape;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.WriteOptions;
import io.github.kamilkrzywanski.barleader.image.GrayImages;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Data Matrix symbols out of focus, shaken and on bent paper that the detector does not read: {@link DmFit} reads them from the gray. */
class DmFitTest {
    private static final String SHORT = "BARLEADER-42";
    private static final String LONG = "https://example.com/a/data/matrix/of/four/regions/out/of/focus?and=on&bent=paper";

    @Test
    void graySamplesStayBetweenTheOuterPixelCentres() {
        GrayU8 image = new GrayU8(2, 2);
        image.set(1, 0, 40);
        image.set(0, 1, 80);
        image.set(1, 1, 120);
        assertEquals(0, GridPattern.gray(image, -1, 0.5));
        assertEquals(60, GridPattern.gray(image, 1, 1));
        assertEquals(120 * 0.999, GridPattern.gray(image, 2, 2), 1e-10);
        assertEquals(GridPattern.gray(image, 1.5, 0.5), GridPattern.gray(image, 100, -100));
    }

    @Test
    void readsSymbolsOutOfFocus() {
        int byDetector = 0;
        for (String text : List.of(SHORT, LONG)) {
            for (int degrees : new int[]{0, 17, 45, 100, 250}) {
                Photo photo = new Photo(code(text), 4, degrees).bend(0).defocus(0.9);
                byDetector += DataMatrixDetector.read(photo.image).size();
                assertRead(photo, photo.image, text, text.length() + " characters at " + degrees + "°");
            }
        }
        assertTrue(byDetector <= 3, "the detector reads " + byDetector + " of 10 itself: the test shows nothing");
    }

    @Test
    void readsShakenSymbols() {
        for (int degrees : new int[]{0, 30, 200}) {
            assertRead(new Photo(code(SHORT), 4, degrees).bend(0).shake(1.5, 25), SHORT, "at " + degrees + "°");
        }
    }

    @Test
    void readsSymbolsOnBentPaper() {
        for (int degrees : new int[]{0, 60, 135}) {
            assertRead(new Photo(code(LONG), 4, degrees).bend(0.8).defocus(0.4), LONG, "at " + degrees + "°");
        }
    }

    @Test
    void readsLightSymbolsOnDark() {
        Photo photo = new Photo(code(SHORT), 6, 17).bend(0).defocus(0.6);
        assertRead(photo, GrayImages.invert(photo.image), SHORT, "light on dark");
    }

    @Test
    void readsRectangularSymbols() {
        Barcode code = BarcodeWriter.encode(BarcodeType.DATA_MATRIX, SHORT, WriteOptions.defaults().dataMatrixShape(DataMatrixShape.RECTANGLE));
        assertTrue(code.width() > code.height());
        for (int degrees : new int[]{0, 30, 110}) {
            assertRead(new Photo(code, 6, degrees).bend(0).defocus(0.6), SHORT, "at " + degrees + "°");
        }
    }

    /** The reader takes the step by itself: one symbol without findAll, both of a photo with it. */
    @Test
    void theReaderReadsThem() {
        GrayU8 both = Photo.beside(new Photo(code(SHORT), 4, 17).bend(0).defocus(0.9).image, new Photo(code(LONG), 4, 100).bend(0).defocus(0.9).image);
        for (ReadOptions options : List.of(ReadOptions.fast(), ReadOptions.aggressive())) {
            assertEquals(1, read(both, options).size());
            assertEquals(List.of(SHORT, LONG), read(both, options.findAll(true)).stream().map(BarcodeHit::text).sorted().toList());
        }
        Photo photo = new Photo(code(SHORT), 4, 17).bend(0).defocus(0.9);
        assertEquals(List.of("dm-fit"), read(photo.image, ReadOptions.fast()).stream().map(BarcodeHit::attempt).toList());
    }

    /** A symbol already read is left alone. */
    @Test
    void leavesOutWhatIsRead() {
        Photo photo = new Photo(code(SHORT), 6, 17).bend(0).defocus(0.6);
        List<DataMatrixDetector.Found> found = DmFit.read(photo.image, List.of(), true);
        assertEquals(1, found.size());
        assertEquals(List.of(), DmFit.read(photo.image, List.of(found.get(0).corners()), true));
    }

    @Test
    void readsNothingInNoiseAndEmptyFrames() {
        Random random = new Random(7);
        GrayU8 image = new GrayU8(400, 300);
        java.util.Arrays.fill(image.data, (byte) 220);
        // A square of random modules with the L of a symbol, and one without.
        for (int left : new int[]{40, 220}) {
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    boolean dark = left == 40 && (x == 0 || y == 15) || random.nextBoolean();
                    for (int i = 0; i < 64; i++) {
                        image.set(left + 8 * x + i % 8, 80 + 8 * y + i / 8, dark ? 30 : 220);
                    }
                }
            }
        }
        assertEquals(List.of(), DmFit.read(image, List.of(), true));
        assertEquals(List.of(), DmFit.read(new GrayU8(400, 300), List.of(), true));
        assertEquals(List.of(), DmFit.read(new GrayU8(3, 2), List.of(), true));
    }

    private static List<BarcodeHit> read(GrayU8 image, ReadOptions options) {
        return BarcodeReader.sequential().read(image.data, image.width, image.height, options.timeBudgetMillis(Long.MAX_VALUE));
    }

    private static Barcode code(String text) {
        return BarcodeWriter.encode(BarcodeType.DATA_MATRIX, text, WriteOptions.defaults().dataMatrixShape(DataMatrixShape.SQUARE));
    }

    private static void assertRead(Photo photo, String text, String what) {
        assertRead(photo, photo.image, text, what);
    }

    private static void assertRead(Photo photo, GrayU8 image, String text, String what) {
        List<DataMatrixDetector.Found> found = DmFit.read(image, List.of(), true);
        assertEquals(List.of(text), found.stream().map(DataMatrixDetector.Found::text).toList(), what);
        List<ImagePoint> corners = found.get(0).corners();
        double[][] expected = {photo.pixel(0, 0), photo.pixel(photo.width, 0), photo.pixel(photo.width, photo.height), photo.pixel(0, photo.height)};
        for (int i = 0; i < 4; i++) {
            double off = Math.hypot(corners.get(i).x() - expected[i][0], corners.get(i).y() - expected[i][1]);
            assertTrue(off < 1.5 * photo.module, what + ": corner " + i + " is " + off + " pixels off");
        }
    }
}
