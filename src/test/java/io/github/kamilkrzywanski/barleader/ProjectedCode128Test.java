/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProjectedCode128Test {
    @Test
    void tiltedRowsExposeDifferentPartsOfSubpixelBars() {
        var label = BarcodeWriter.encode(BarcodeType.CODE_128, "KT843095671XX", WriteOptions.defaults().quietZone(0));
        GrayU8 image = new GrayU8(300, 180);
        double cos = StrictMath.cos(0.25);
        double sin = StrictMath.sin(0.25);
        // Nine samples of a slightly blurred print with just 0.88 pixels per module.
        for (int y = 0; y < image.height; y++) {
            for (int x = 0; x < image.width; x++) {
                double along = (x - 150) * cos + (y - 90) * sin;
                int ink = 0;
                if (Math.abs((y - 90) * cos - (x - 150) * sin) < 30) {
                    for (int j = -4; j <= 4; j++) {
                        int u = (int) Math.floor((along + j * 0.14) / 0.88 + label.width() * 0.5);
                        if (u >= 0 && u < label.width() && label.isDark(u, 0)) {
                            ink++;
                        }
                    }
                }
                image.set(x, y, 240 - ink * 24);
            }
        }
        var hits = BarcodeReader.sequential().read(image.data, image.width, image.height, ReadOptions.aggressive());
        assertEquals(1, hits.size());
        assertEquals(label.text(), hits.get(0).text());
        assertEquals(Symbology.CODE_128, hits.get(0).symbology());
    }
}
