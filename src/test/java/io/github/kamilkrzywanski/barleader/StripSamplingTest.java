/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.GrayImages;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The strips of {@link BarStrips}, sampled when first read, give every byte the loop they replaced
 * gave, kept here as the reference.
 */
class StripSamplingTest {

    @Test
    void stripsInsidePartlyAndFullyOutside() {
        Random random = new Random(7);
        for (int k = 0; k < 400; k++) {
            int width = 1 + random.nextInt(k % 4 == 0 ? 8 : 700);
            int height = 1 + random.nextInt(k % 4 == 1 ? 8 : 500);
            GrayU8 gray = random(width, height, random);
            double spread = k % 3 == 0 ? 0.5 : k % 3 == 1 ? 1.2 : 4;
            double originX = width / 2.0 + (random.nextDouble() - 0.5) * width * spread;
            double originY = height / 2.0 + (random.nextDouble() - 0.5) * height * spread;
            double angle = k % 5 == 0 ? Math.PI / 2 * random.nextInt(4) : random.nextDouble() * 2 * Math.PI;
            int stripWidth = 1 + random.nextInt(k % 7 == 0 ? 3 : 600);
            int stripHeight = 1 + random.nextInt(k % 7 == 1 ? 3 : 300);
            check(gray, stripWidth, stripHeight, originX, originY, Math.cos(angle), Math.sin(angle));
        }
    }

    @Test
    void theStripsFoundOnPhotos() throws Exception {
        File[] photos = new File("src/test/resources/artelab/Dataset1").listFiles((dir, name) -> name.endsWith(".jpg"));
        assertNotNull(photos);
        Arrays.sort(photos);
        int strips = 0;
        for (File photo : photos) {
            BufferedImage image = ImageIO.read(photo);
            GrayU8 gray = GrayImages.from(image);
            List<LinearBand.Crop> found = BarStrips.find(gray, 8);
            for (LinearBand.Crop strip : found) {
                int width = strip.width();
                int height = strip.height();
                GrayU8 expected = new GrayU8(width, height);
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        // the map of a strip is the sum the old loop sampled at, in its order
                        var p = strip.toSource().toSource(x, y);
                        expected.set(x, y, CropSamplingTest.referenceBilinear(gray, p.x(), p.y()));
                    }
                }
                assertEquals(width, strip.image().width, photo.getName());
                assertEquals(height, strip.image().height, photo.getName());
                assertArrayEquals(expected.data, strip.image().data, photo.getName());
                strips++;
            }
        }
        assertNotEquals(0, strips, "no strip found on the photos");
    }

    private static GrayU8 random(int width, int height, Random random) {
        GrayU8 gray = new GrayU8(width, height);
        random.nextBytes(gray.data);
        return gray;
    }

    private static void check(GrayU8 gray, int width, int height, double originX, double originY, double ux, double uy) {
        GrayU8 expected = reference(gray, width, height, originX, originY, ux, uy);
        GrayU8 actual = BarStrips.sample(gray, width, height, originX, originY, ux, uy);
        assertArrayEquals(expected.data, actual.data, gray.width + "x" + gray.height + " strip " + width + "x" + height);
    }

    /** The strip as it was sampled before: each pixel through the bilinear sampler of an image, at the sum of its map. */
    static GrayU8 reference(GrayU8 gray, int width, int height, double originX, double originY, double ux, double uy) {
        GrayU8 image = new GrayU8(width, height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.set(x, y, CropSamplingTest.referenceBilinear(gray, originX + ux * x - uy * y, originY + uy * x + ux * y));
            }
        }
        return image;
    }
}
