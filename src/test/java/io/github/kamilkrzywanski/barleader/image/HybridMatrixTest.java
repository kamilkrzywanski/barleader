/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.image;

import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The hybrid black matrix, thresholded in one piece and side by side in bands, is ZXing's {@code HybridBinarizer} pixel
 * for pixel, on frames whose sides are and are not multiples of a block.
 */
class HybridMatrixTest {
    @Test
    void theHybridMatrixIsZxings() throws Exception {
        Random random = new Random(23);
        int[][] sizes = {{40, 40}, {41, 47}, {64, 64}, {130, 77}, {517, 389}, {1031, 211}, {200, 1001}};
        for (int[] size : sizes) {
            int width = size[0];
            int height = size[1];
            GrayU8 gray = new GrayU8(width, height);
            // light and dark patches over a gradient, so blocks are flat, edged and in between
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    if (y < 8) {
                        gray.set(x, y, x < 8 ? 255 : 0);
                        continue;
                    }
                    int base = 60 + 140 * x / width;
                    boolean patch = ((x / 13) + (y / 9)) % 3 == 0;
                    gray.set(x, y, Math.max(0, Math.min(255, (patch ? base / 3 : base) + random.nextInt(21) - 10)));
                }
            }
            BitMatrix zxing = new HybridBinarizer(new PlanarYUVLuminanceSource(gray.data, width, height, 0, 0, width, height, false))
                    .getBlackMatrix();
            BlackMatrix sequential = BinaryBitmap.hybrid(new GrayLuminanceSource(gray)).getBlackMatrix();
            BlackMatrix banded = BinaryBitmap.hybrid(new GrayLuminanceSource(gray))
                    .sideBySide(tasks -> tasks.forEach(Runnable::run)).getBlackMatrix();
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    assertEquals(zxing.get(x, y), sequential.get(x, y), width + "x" + height + " at " + x + "," + y);
                    assertEquals(zxing.get(x, y), banded.get(x, y), width + "x" + height + " banded at " + x + "," + y);
                }
            }
        }
    }
}
