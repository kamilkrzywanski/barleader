// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.wasm.shim.io.github.kamilkrzywanski.barleader.image;

import java.awt.image.BufferedImage;

/** The rows of an ARGB image, without the layouts of Java 2D. */
final class RgbRows {
    private final BufferedImage image;

    RgbRows(BufferedImage image) {
        this.image = image;
    }

    boolean isGeneric() {
        return false;
    }

    boolean isByteGray() {
        return false;
    }

    void readGray(int y, byte[] out) {
        throw new UnsupportedOperationException();
    }

    void read(int y, int[] argb) {
        int width = image.getWidth();
        image.getRGB(0, y, width, 1, argb, 0, width);
    }
}
