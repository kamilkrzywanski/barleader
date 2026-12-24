// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.wasm.shim.io.github.kamilkrzywanski.barleader.image;

import java.awt.image.BufferedImage;

/** The reader's shortcuts through Java 2D rasters. There are none here, so it reads {@link RgbRows}. */
final class DirectGray {
    private DirectGray() {
    }

    static DirectGray of(BufferedImage image) {
        return null;
    }

    boolean isGray() {
        throw new UnsupportedOperationException();
    }

    boolean sampleRow(int width, int y, int step, boolean compare, byte[] row) {
        throw new UnsupportedOperationException();
    }

    void convertRows(int width, int from, int to, byte[] out, byte[] zout) {
        throw new UnsupportedOperationException();
    }

    long channels(int width, int height, byte[] bright, byte[] dark, int coloured) {
        throw new UnsupportedOperationException();
    }
}
