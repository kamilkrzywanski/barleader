/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A gray file holds the same samples as the luminance of its RGB copy, but Java takes them for linear
 * light. A label with less than a pixel per module must read from the samples and from both images.
 */
class GrayPngTest {
    private static final int WIDTH = 96;
    private static final int HEIGHT = 40;
    private static final double PITCH = 0.72;

    @Test
    void aGrayPngReadsLikeItsSamplesAndItsRgbCopy() throws IOException {
        for (String text : new String[]{"4006381333931", "5901234123457"}) {
            byte[] samples = label(text);
            var gray = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_BYTE_GRAY);
            gray.getRaster().setDataElements(0, 0, WIDTH, HEIGHT, samples);
            var rgb = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
            for (int i = 0; i < samples.length; i++) {
                rgb.setRGB(i % WIDTH, i / WIDTH, (samples[i] & 255) * 0x010101);
            }
            var bytes = new ByteArrayOutputStream();
            ImageIO.write(gray, "png", bytes);
            var png = ImageIO.read(new ByteArrayInputStream(bytes.toByteArray()));
            assertEquals(BufferedImage.TYPE_BYTE_GRAY, png.getType());

            var options = ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE);
            var reader = BarcodeReader.sequential();
            List<BarcodeHit> hits = reader.read(samples, WIDTH, HEIGHT, options);
            assertEquals(List.of(text), hits.stream().map(BarcodeHit::text).toList());
            assertEquals(hits, reader.read(png, options));
            assertEquals(hits, reader.read(rgb, options));
        }
    }

    /** Each pixel is as dark as the share of it that the bars cover. */
    private static byte[] label(String text) {
        var code = BarcodeWriter.encode(BarcodeType.EAN_13, text, WriteOptions.defaults().quietZone(0));
        byte[] samples = new byte[WIDTH * HEIGHT];
        for (int x = 0; x < WIDTH; x++) {
            double ink = 0;
            for (int m = 0; m < code.width(); m++) {
                if (code.isDark(m, 0)) {
                    double left = 13.3 + m * PITCH;
                    ink += Math.max(0, Math.min(left + PITCH, x + 1) - Math.max(left, x));
                }
            }
            for (int y = 0; y < HEIGHT; y++) {
                samples[y * WIDTH + x] = (byte) Math.round(255 * (1 - ink));
            }
        }
        return samples;
    }
}
