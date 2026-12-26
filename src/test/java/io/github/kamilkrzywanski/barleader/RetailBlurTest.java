/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RetailBlurTest {
    private static final ReadOptions OPTIONS = ReadOptions.aggressive().timeBudgetMillis(Long.MAX_VALUE);

    @Test
    void theStripFitCannotSupplyARequiredSupplement() {
        var reader = BarcodeReader.sequential();
        for (Symbology format : new Symbology[]{Symbology.EAN_13, Symbology.UPC_A}) {
            boolean upc = format == Symbology.UPC_A;
            String text = upc ? "036000291452" : "5901234123457";
            BufferedImage image = tilted(BarcodeWriter.encode(upc ? BarcodeType.UPC_A : BarcodeType.EAN_13, text));
            var options = ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE).symbologies(format);
            assertEquals(text, reader.read(image, options).get(0).text());
            for (boolean all : new boolean[]{false, true}) {
                var required = options.findAll(all).eanAddOn(EanAddOn.REQUIRE);
                assertTrue(reader.read(image, required).isEmpty());
                assertTrue(BarcodeReader.parallel().read(image, required).isEmpty());
            }
        }
    }

    private static BufferedImage tilted(Barcode code) {
        double angle = Math.toRadians(10);
        double c = StrictMath.cos(angle);
        double s = StrictMath.sin(angle);
        var image = new BufferedImage(280, 132, BufferedImage.TYPE_BYTE_GRAY);
        for (int y = -66; y < 66; y++) {
            for (int x = -140; x < 140; x++) {
                int ink = 0;
                if (Math.abs(y * c - x * s) < 24) {
                    for (int i = -4; i <= 4; i++) {
                        int k = (int) Math.floor((x * c + y * s + i * .125) / 2.1 + code.width() * .5);
                        if (k >= 0 && k < code.width() && code.isDark(k, 0)) {
                            ink++;
                        }
                    }
                }
                image.getRaster().setSample(x + 140, y + 66, 0, 220 - 20 * ink);
            }
        }
        return image;
    }

    @Test
    void blurredBarsOutsideTheLocatedRows() {
        BufferedImage image = blurred(BarcodeType.EAN_13, "2817339883864", 1075300);
        var hits = BarcodeReader.sequential().read(image, OPTIONS);
        assertEquals(1, hits.size());
        assertEquals("2817339883864", hits.get(0).text());
        assertEquals(hits, BarcodeReader.parallel().read(image, OPTIONS));
        assertTrue(BarcodeReader.sequential().read(image, OPTIONS.symbologies(Symbology.UPC_A)).isEmpty());
        assertTrue(BarcodeReader.sequential().read(image, OPTIONS.eanAddOn(EanAddOn.REQUIRE)).isEmpty());
    }

    @Test
    void shortBarsDoNotLoseTheirDirectionToSubsampling() {
        var image = blurred(BarcodeType.UPC_A, "938176866536", 1423947);
        var hits = BarcodeReader.sequential().read(image, OPTIONS);
        assertEquals(1, hits.size());
        assertEquals("938176866536", hits.get(0).text());
        assertEquals(hits, BarcodeReader.parallel().read(image, OPTIONS));
    }

    @Test
    void verticalUpcUsesTheRequestedFormat() {
        BufferedImage image = blurred(BarcodeType.UPC_A, "082882268839", 1111667);
        var hits = BarcodeReader.sequential().read(image, OPTIONS);
        assertEquals(1, hits.size());
        assertEquals(Symbology.UPC_A, hits.get(0).symbology());
        assertEquals("082882268839", hits.get(0).text());
        assertEquals(hits, BarcodeReader.parallel().read(image, OPTIONS));
        var ean = BarcodeReader.sequential().read(image, OPTIONS.symbologies(Symbology.EAN_13));
        assertEquals("0082882268839", ean.get(0).text());
    }

    @Test
    void checksConflictingNumbersAgainstTheOriginalBars() {
        assertNumber(BarcodeType.UPC_A, "797614252702", 1053165);
        assertNumber(BarcodeType.UPC_A, "730383239420", 1084199);
        assertNumber(BarcodeType.EAN_13, "7896234859575", 1222076);
        assertNumber(BarcodeType.UPC_A, "724939827681", 1329805);
    }

    private static void assertNumber(BarcodeType type, String text, int seed) {
        var image = blurred(type, text, seed);
        var hits = BarcodeReader.sequential().read(image, OPTIONS);
        assertEquals(1, hits.size());
        assertEquals(text, hits.get(0).text());
        assertEquals(hits, BarcodeReader.parallel().read(image, OPTIONS));
    }

    // Render fractional modules at a slight slant, then blur across the bars and add sensor noise.
    private static BufferedImage blurred(BarcodeType type, String text, int seed) {
        var code = BarcodeWriter.encode(type, text);
        Random random = new Random(seed * 17L);
        double module = 1.2 + random.nextDouble() * 1.8;
        double sigma = (0.35 + random.nextDouble() * 0.75) * module;
        int height = 75 + random.nextInt(50);
        boolean rotate = random.nextInt(3) == 0;
        double skew = (random.nextDouble() - 0.5) * 0.06;
        int width = (int) (code.width() * module) + 60;
        int paper = 170 + random.nextInt(70);
        int ink = 30 + random.nextInt(60);
        double noise = random.nextDouble() * 7;
        BufferedImage image = new BufferedImage(rotate ? height : width, rotate ? width : height,
                BufferedImage.TYPE_BYTE_GRAY);
        int radius = (int) Math.ceil(3 * sigma);
        double[] row = new double[width];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                row[x] = paper;
                for (int k = 0; k < 4; k++) {
                    int i = (int) Math.floor((x + (k + 0.5) / 4 - 30 - skew * y) / module);
                    if (y >= 25 && y < height - 25 && i >= 0 && i < code.width() && code.isDark(i, 0)) {
                        row[x] += (ink - paper) / 4.0;
                    }
                }
            }
            for (int x = 0; x < width; x++) {
                double sum = 0;
                double weight = 0;
                for (int i = -radius; i <= radius; i++) {
                    double w = Math.exp(-i * i / (2 * sigma * sigma));
                    sum += w * row[Math.max(0, Math.min(width - 1, x + i))];
                    weight += w;
                }
                int value = (int) (sum / weight + noise * random.nextGaussian());
                image.getRaster().setSample(rotate ? height - 1 - y : x, rotate ? x : y, 0, Math.max(0, Math.min(255, value)));
            }
        }
        return image;
    }
}
