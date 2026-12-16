/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Patches of edges in two directions: a matrix symbol is one whichever way it is turned, a linear symbol and a line of text are not. */
class TextureBoxesTest {
    private static final int WIDTH = 900;
    private static final int HEIGHT = 720;

    @Test
    void findsAMatrixSymbolWhicheverWayItIsTurned() {
        for (BarcodeType type : new BarcodeType[]{BarcodeType.DATA_MATRIX, BarcodeType.QR_CODE, BarcodeType.AZTEC}) {
            Barcode symbol = BarcodeWriter.encode(type, "PATCH OF TEXTURE");
            for (int degrees = 0; degrees < 90; degrees += 15) {
                GrayU8 frame = blank();
                draw(frame, symbol, 4, symbol.height(), 600, 400, degrees);
                List<TextureBoxes.Box> boxes = TextureBoxes.find(frame);
                assertEquals(1, boxes.size(), type + " at " + degrees + "°: " + boxes);
                TextureBoxes.Box box = boxes.get(0);
                assertTrue(box.x0() < 600 && box.x1() > 600 && box.y0() < 400 && box.y1() > 400, type + " at " + degrees + "°: " + box);
                double side = symbol.width() * 4 * 1.42 + 48;
                assertTrue(box.x1() - box.x0() <= side && box.y1() - box.y0() <= side, type + " at " + degrees + "°: " + box);
            }
        }
    }

    @Test
    void findsNoPatchOnALinearSymbolALineOfTextOrNoise() {
        for (int degrees = 0; degrees < 180; degrees += 15) {
            GrayU8 frame = blank();
            Barcode linear = BarcodeWriter.encode(BarcodeType.CODE_128, "LINEAR-12345");
            draw(frame, linear, 3, 35, 450, 360, degrees);
            assertEquals(List.of(), TextureBoxes.find(frame), "Code 128 at " + degrees + "°");
        }
        GrayU8 text = blank();
        Random random = new Random(5);
        for (int x = 100; x < 800; x += 3) {
            for (int y = 300; y < 324; y += 3) {
                if (random.nextBoolean()) {
                    fill(text, x, y, 3, 40);
                }
            }
        }
        assertEquals(List.of(), TextureBoxes.find(text), "a line of print");
        GrayU8 noise = blank();
        for (int i = 0; i < noise.data.length; i++) {
            noise.data[i] = (byte) (200 + random.nextInt(41) - 20);
        }
        assertEquals(List.of(), TextureBoxes.find(noise), "noise");
    }

    @Test
    void takesFramesOfAnySize() {
        for (int[] size : new int[][]{{1, 1}, {7, 300}, {31, 31}, {32, 32}, {33, 2000}, {2801, 1402}}) {
            assertEquals(List.of(), TextureBoxes.find(new GrayU8(size[0], size[1])));
        }
    }

    private static GrayU8 blank() {
        GrayU8 frame = new GrayU8(WIDTH, HEIGHT);
        java.util.Arrays.fill(frame.data, (byte) 225);
        return frame;
    }

    private static void fill(GrayU8 frame, int x0, int y0, int side, int value) {
        for (int y = y0; y < y0 + side; y++) {
            for (int x = x0; x < x0 + side; x++) {
                frame.set(x, y, value);
            }
        }
    }

    /** {@code symbol} about {@code cx}, {@code cy}, its modules {@code module} pixels wide and {@code rows} of them high. */
    private static void draw(GrayU8 frame, Barcode symbol, double module, int rows, double cx, double cy, int degrees) {
        double cos = Math.cos(Math.toRadians(degrees));
        double sin = Math.sin(Math.toRadians(degrees));
        for (int y = 0; y < frame.height; y++) {
            for (int x = 0; x < frame.width; x++) {
                double u = ((x + 0.5 - cx) * cos + (y + 0.5 - cy) * sin) / module + symbol.width() / 2.0;
                double v = (-(x + 0.5 - cx) * sin + (y + 0.5 - cy) * cos) / module + rows / 2.0;
                if (u >= 0 && v >= 0 && u < symbol.width() && v < rows && symbol.isDark((int) u, symbol.height() == 1 ? 0 : (int) v)) {
                    frame.set(x, y, 30);
                }
            }
        }
    }
}
