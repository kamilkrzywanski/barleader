/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.locate.dm.DmGeometry.Bits;
import io.github.kamilkrzywanski.barleader.locate.dm.QrConcentric.Ring;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** QR, Micro QR and rMQR read the finder patterns of one search as they read their own. */
class SharedFindersTest {

    @Test
    void qrSortsACopyAndTheOthersSeeThePatternsInTheirOrder() throws Exception {
        // a small QR code above and right of a large one: found top to bottom, the patterns are not in order of size
        GrayU8 gray = new GrayU8(900, 700);
        Arrays.fill(gray.data, (byte) 255);
        paint(gray, new QRCodeWriter().encode("SMALL", BarcodeFormat.QR_CODE, 0, 0), 560, 40, 6);
        paint(gray, new QRCodeWriter().encode("LARGE ONE", BarcodeFormat.QR_CODE, 0, 0), 40, 220, 16);
        Bits bits = DmBinarizer.blackMatrix(gray);

        QrDetector.Finders finders = new QrDetector.Finders(bits);
        List<Ring> found = List.copyOf(finders.get());
        List<Ring> bySize = new ArrayList<>(found);
        bySize.sort((left, right) -> Double.compare(right.size, left.size));
        assertNotEquals(found, bySize, "the test needs patterns found out of their order of size");

        assertEquals(texts(QrDetector.read(bits)), texts(QrDetector.read(bits, finders, true)));
        assertEquals(List.of("LARGE ONE", "SMALL"), texts(QrDetector.read(bits, finders, true)).stream().sorted().toList());
        assertEquals(found, finders.get(), "QR sorts its own copy");
        assertEquals(MicroQrDetector.read(bits).size(), MicroQrDetector.read(bits, finders).size());
        assertEquals(RmqrDetector.read(bits).size(), RmqrDetector.read(bits, finders).size());
        assertEquals(found, finders.get());
    }

    private static void paint(GrayU8 gray, BitMatrix symbol, int left, int top, int module) {
        for (int y = 0; y < symbol.getHeight(); y++) {
            for (int x = 0; x < symbol.getWidth(); x++) {
                if (symbol.get(x, y)) {
                    for (int dy = 0; dy < module; dy++) {
                        for (int dx = 0; dx < module; dx++) {
                            gray.set(left + x * module + dx, top + y * module + dy, 0);
                        }
                    }
                }
            }
        }
    }

    private static List<String> texts(List<QrDetector.Found> found) {
        return found.stream().map(QrDetector.Found::text).toList();
    }
}
