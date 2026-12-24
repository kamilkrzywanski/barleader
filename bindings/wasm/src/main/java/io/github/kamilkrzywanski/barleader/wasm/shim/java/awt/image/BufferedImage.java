// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.wasm.shim.java.awt.image;

import java.awt.image.WritableRaster;

/** An ARGB image over one array, with the methods the reader calls. */
public class BufferedImage {
    public static final int TYPE_INT_ARGB = 2;

    private final int width;
    private final int height;
    private int[] pixels;
    private int offset;
    private int stride;

    public BufferedImage(int width, int height, int type) {
        this.width = width;
        this.height = height;
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    /** Keeps {@code argb} itself and only takes the whole image. */
    public void setRGB(int x, int y, int width, int height, int[] argb, int offset, int stride) {
        if (x != 0 || y != 0 || width != this.width || height != this.height) {
            throw new UnsupportedOperationException();
        }
        this.pixels = argb;
        this.offset = offset;
        this.stride = stride;
    }

    public int getRGB(int x, int y) {
        return pixels[offset + y * stride + x];
    }

    public int[] getRGB(int x, int y, int width, int height, int[] argb, int offset, int stride) {
        for (int row = 0; row < height; row++) {
            System.arraycopy(pixels, this.offset + (y + row) * this.stride + x, argb, offset + row * stride, width);
        }
        return argb;
    }

    /** Shares the pixels, as in Java 2D. */
    public BufferedImage getSubimage(int x, int y, int width, int height) {
        BufferedImage part = new BufferedImage(width, height, TYPE_INT_ARGB);
        part.pixels = pixels;
        part.offset = offset + y * stride + x;
        part.stride = stride;
        return part;
    }

    public WritableRaster getRaster() {
        throw new UnsupportedOperationException();
    }
}
