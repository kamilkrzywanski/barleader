/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CameraReaderTest {
    @Test
    void aMovingEanCannotBecomeAnUpcEAtTheCropBoundary() {
        var reader = new CameraReader(BarcodeReader.sequential());
        assertEquals("5901234123457", reader.read(label(180, "5901234123457"), 1000, 500).get(0).text());
        // The previous rectangle ends at x=606, just after the new centre guard.
        var hit = reader.read(label(453, "4000492512476"), 1000, 500).get(0);
        assertEquals(Symbology.EAN_13, hit.symbology());
        assertEquals("4000492512476", hit.text());
    }

    private static byte[] label(int left, String text) {
        var code = BarcodeWriter.encode(BarcodeType.EAN_13, text, WriteOptions.defaults().quietZone(0));
        byte[] frame = new byte[1000 * 500];
        Arrays.fill(frame, (byte) 255);
        for (int y = 190; y < 310; y++) {
            for (int x = 0; x < code.width() * 3; x++) {
                if (code.isDark(x / 3, 0)) {
                    frame[y * 1000 + left + x] = 0;
                }
            }
        }
        return frame;
    }

    @Test
    void followsNewPixelsAndFallsBackAfterMotion() {
        var reader = new CameraReader(BarcodeReader.sequential());
        byte[] plane = new byte[650 * 360 + 3];
        for (int x : new int[]{40, 48, 480}) {
            Arrays.fill(plane, (byte) 255);
            String text = "frame-" + x;
            var qr = BarcodeWriter.encode(BarcodeType.QR_CODE, text);
            for (int y = 0; y < qr.height() * 4; y++) {
                for (int i = 0; i < qr.width() * 4; i++) {
                    if (qr.isDark(i / 4, y / 4)) {
                        plane[3 + (y + 90) * 650 + x + i] = 0;
                    }
                }
            }
            var hits = reader.read(plane, 3, 650, 640, 360);
            assertEquals(1, hits.size());
            assertEquals(text, hits.get(0).text());
            assertTrue(hits.get(0).corners().stream().allMatch(p -> p.x() >= x && p.y() >= 90));
            assertThrows(IllegalArgumentException.class, () -> reader.read(plane, 3, 650, 640, 361));
        }
        Arrays.fill(plane, (byte) 255);
        assertEquals(List.of(), reader.read(plane, 3, 650, 640, 360));
        reader.reset();
        assertEquals(List.of(), reader.read(plane, 320, 180));
    }
}
