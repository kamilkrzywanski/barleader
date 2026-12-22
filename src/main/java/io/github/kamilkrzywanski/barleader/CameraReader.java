/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.PixelMap;

import java.util.List;
import java.util.Objects;

/**
 * An opt-in single-symbol reader for consecutive camera frames. Reads a small region
 * around the last detection first, then the whole frame in fast mode on a miss.
 * A symbol in that region takes priority over others. Each frame is decoded anew.
 *
 * <p>Use one instance per stream on one thread. Only the search rectangle and frame
 * dimensions survive a call. A resize or a miss clears the rectangle.
 */
public final class CameraReader {
    private static final ReadOptions PROBE = ReadOptions.quick().maxAttempts(1).timeBudgetMillis(50);
    private final BarcodeReader reader;
    private int frameWidth;
    private int frameHeight;
    private int left;
    private int top;
    private int cropWidth;
    private int cropHeight;

    /** Use the supplied reader for both the local probe and the full-frame fallback. */
    public CameraReader(BarcodeReader reader) {
        this.reader = Objects.requireNonNull(reader, "reader");
    }

    /** Forget the previous location, for example after switching cameras. */
    public void reset() {
        cropWidth = 0;
    }

    /** Read tightly packed 8-bit luminance, returning at most one hit in frame coordinates. */
    public List<BarcodeHit> read(byte[] pixels, int width, int height) {
        return read(pixels, 0, width, width, height);
    }

    /**
     * Read a Y plane with the given byte offset and row stride. The optional local probe
     * has its own 50 ms budget in addition to the normal fast read on a miss.
     */
    public List<BarcodeHit> read(byte[] pixels, int offset, int rowStride, int width, int height) {
        BarcodeReader.checkPlane(pixels, offset, rowStride, width, height);
        List<BarcodeHit> hits = List.of();
        if (cropWidth > 0 && width == frameWidth && height == frameHeight) {
            var local = reader.read(pixels, offset + top * rowStride + left, rowStride, cropWidth, cropHeight, PROBE);
            // The crop can end at the centre guard of a longer EAN. Only
            // the whole frame can disambiguate its left half from a UPC-E.
            if (!local.isEmpty() && local.get(0).symbology() != Symbology.UPC_E) {
                hits = ScanFrame.moved(local, PixelMap.IDENTITY, left, top);
            }
        }
        reset();
        if (hits.isEmpty()) {
            hits = reader.read(pixels, offset, rowStride, width, height, ReadOptions.fast());
        }
        if (!hits.isEmpty() && hits.get(0).symbology() != Symbology.UPC_E) {
            remember(hits.get(0).corners(), width, height);
        }
        return hits;
    }

    private void remember(List<ImagePoint> corners, int width, int height) {
        if (corners.size() < 2) {
            return;
        }
        double x0 = width, y0 = height, x1 = 0, y1 = 0;
        for (ImagePoint point : corners) {
            x0 = Math.min(x0, point.x());
            y0 = Math.min(y0, point.y());
            x1 = Math.max(x1, point.x());
            y1 = Math.max(y1, point.y());
        }
        // A linear reader gives only a scan line. Leave room on both sides
        // for movement, the rest of the bars and the quiet zones.
        double margin = Math.max(24, Math.max(x1 - x0, y1 - y0) / 2);
        left = Math.max(0, (int) Math.floor(x0 - margin));
        top = Math.max(0, (int) Math.floor(y0 - margin));
        int w = Math.min(width, (int) Math.ceil(x1 + margin)) - left;
        int h = Math.min(height, (int) Math.ceil(y1 + margin)) - top;
        if (w >= 2 && h >= 2 && (long) w * h < (long) width * height / 2) {
            frameWidth = width;
            frameHeight = height;
            cropWidth = w;
            cropHeight = h;
        }
    }
}
