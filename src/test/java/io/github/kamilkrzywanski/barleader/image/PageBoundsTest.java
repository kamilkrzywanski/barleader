/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.image;

import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.BarcodeType;
import io.github.kamilkrzywanski.barleader.BarcodeWriter;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class PageBoundsTest {
    @Test
    void matchesFullConversionOnRaggedSubimagesAndRepeatedRows() {
        Random random = new Random(4302);
        for (int type : new int[]{BufferedImage.TYPE_BYTE_GRAY, BufferedImage.TYPE_INT_RGB,
                BufferedImage.TYPE_INT_ARGB, BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_4BYTE_ABGR}) {
            BufferedImage parent = new BufferedImage(523, 499, type);
            var image = parent.getSubimage(7, 5, 509, 487);
            assertNull(ContentBounds.beforeConversion(image));
            for (int y = 128; y < 258; y++) {
                for (int x = 130; x < 280; x++) {
                    image.setRGB(x, y, y < 220 ? x * 1234567 : random.nextInt());
                }
            }
            int[] box = ContentBounds.find(GrayImages.from(image));
            assertNotNull(box);
            assertArrayEquals(box, ContentBounds.beforeConversion(image));
            image.setRGB(0, 0, -1);
            image.setRGB(508, 486, -1);
            assertArrayEquals(ContentBounds.find(GrayImages.from(image)), ContentBounds.beforeConversion(image));
        }
    }

    @Test
    void mapsTheCropOnceOnALargePage() {
        BufferedImage page = new BufferedImage(5000, 4000, BufferedImage.TYPE_BYTE_GRAY);
        Arrays.fill(((DataBufferByte) page.getRaster().getDataBuffer()).getData(), (byte) 255);
        var qr = BarcodeWriter.encode(BarcodeType.QR_CODE, "ON-PAGE").toImage(7);
        var g = page.createGraphics();
        g.drawImage(qr, 3600, 2900, null);
        g.dispose();
        var options = ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE);
        var result = BarcodeReader.sequential().read(page, options);
        assertEquals("ON-PAGE", result.get(0).text());
        assertEquals(result, BarcodeReader.parallel().read(page, options));
        for (var point : result.get(0).corners()) {
            assertTrue(point.x() >= 3600 && point.x() <= 3600 + qr.getWidth());
            assertTrue(point.y() >= 2900 && point.y() <= 2900 + qr.getHeight());
        }
    }
}
