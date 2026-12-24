// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.wasm.shim.java.awt.image;

/** Named by the reads of an 8-bit gray image, which arrives here as luminance instead. */
public class WritableRaster {
    private WritableRaster() {
    }

    public Object getDataElements(int x, int y, int width, int height, Object data) {
        throw new UnsupportedOperationException();
    }
}
