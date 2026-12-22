/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.ContentBounds;
import io.github.kamilkrzywanski.barleader.image.Geometry;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.image.PixelMap;
import io.github.kamilkrzywanski.barleader.image.Transformed;

import java.util.ArrayList;
import java.util.List;

/** Cropping, scaling and coordinate maps for one input. Never retain the second luminance plane. */
record ScanFrame(GrayU8 image, int[] box, boolean large, boolean limitParallelism) {
    /**
     * Frames of at least this many pixels run at most {@link #SIDE_BY_SIDE} pieces of a step at once with
     * an executor. Each piece holds a copy of the frame, its black matrix and the matrices of the Data Matrix
     * detector, some 80 MB at 20 megapixels: four at once, on the pool of {@link BarcodeReader#parallel()} and
     * the calling thread, needed 400 MB of heap beside the image where the same read one piece at a time
     * needed 245. Two at once needed 290 MB on a frame of 19.8 megapixels instead of 345, and took 3% longer.
     */
    private static final long SIDE_BY_SIDE_PIXELS = 8_000_000L;
    private static final int SIDE_BY_SIDE = 2;
    /** Frames of at least this many pixels are read where they hold anything ({@link ContentBounds}). */
    private static final long CROP_PIXELS = 20_000_000L;
    /**
     * Threshold for trying a reduced copy before the full frame. Frames of 4
     * megapixels or more took 50% of the CPU of fast mode on our sets and 61% on the Tapirscan set;
     * from 6 megapixels the reduced copy lost no labelled code, read 19 more on our sets and 6 more on
     * Tapirscan and nothing wrong, and fast mode took 18% and 17% less CPU there; from 4 it read a
     * wrong value on four of our images.
     */
    private static final long REDUCE_PIXELS = 6_000_000L;
    /**
     * About the pixels of that reduced copy, below {@link #REDUCE_PIXELS} so a frame just above it
     * is halved. A copy of 2 megapixels read a wrong value on one of our images and two of Tapirscan.
     */
    private static final long REDUCED_PIXELS = 4_000_000L;

    static int[] pageBox(java.awt.image.BufferedImage image) {
        if (image.getWidth() < 2 || image.getHeight() < 2 || (long) image.getWidth() * image.getHeight() < CROP_PIXELS) {
            return null;
        }
        return ContentBounds.beforeConversion(image);
    }

    static ScanFrame prepare(GrayU8 gray) {
        // On a very large canvas, avoid thresholding blank margins on every variant.
        boolean large = pixels(gray) >= CROP_PIXELS;
        int[] box = large ? ContentBounds.find(gray) : null;
        return new ScanFrame(box == null ? gray : ContentBounds.crop(gray, box), box, large, !keepVariants(gray));
    }

    static boolean deferLuminance(int width, int height) {
        return (long) width * height >= SIDE_BY_SIDE_PIXELS;
    }

    static boolean keepVariants(GrayU8 gray) {
        return pixels(gray) < SIDE_BY_SIDE_PIXELS;
    }

    Fanout limit(Fanout fanout) {
        return limitParallelism ? fanout.limited(SIDE_BY_SIDE) : fanout;
    }

    GrayU8 luminance(GrayU8 gray, GrayU8 luma) {
        if (box == null) {
            return luma;
        }
        return gray == luma ? image : ContentBounds.crop(luma, box);
    }

    List<BarcodeHit> toSource(List<BarcodeHit> found) {
        return box == null ? found : moved(found, PixelMap.IDENTITY, box[0], box[1]);
    }

    /**
     * A large frame can hold symbols whose modules span more than a threshold window.
     * Try a box-averaged copy first. With findAll a small second symbol could disappear,
     * so start at full resolution. A copy read with quick mode alone saved less CPU
     * and recovered half as many additional labelled codes as the fast ladder.
     */
    static Preview preview(GrayU8 work, ReadOptions options) {
        long pixels = pixels(work);
        if (pixels < REDUCE_PIXELS || options.findAll()) {
            return null;
        }
        ReadOptions preview = options;
        boolean aggressive = options.mode() == DecodeMode.AGGRESSIVE;
        if (aggressive) {
            // Keep a short custom budget for the full frame. Never run the expensive
            // aggressive tail twice, even if the reduced copy finds nothing.
            if (options.maxAttempts() < ReadOptions.AGGRESSIVE_ATTEMPTS
                    || options.symbologies().stream().noneMatch(ScanFrame::previewFormat)) {
                return null;
            }
            preview = options.mode(DecodeMode.FAST).maxAttempts(ReadOptions.FAST_ATTEMPTS);
        }
        int factor = (int) Math.ceil(Math.sqrt(pixels / (double) REDUCED_PIXELS));
        if (Math.min(work.width, work.height) / factor < 2) {
            return null;
        }
        Transformed small = Geometry.boxDownscaled(work, factor);
        return new Preview(preview, small, aggressive);
    }

    record Preview(ReadOptions options, Transformed small, boolean aggressive) {
        List<BarcodeHit> toSource(List<BarcodeHit> read) {
            List<BarcodeHit> reduced = new ArrayList<>(read);
            if (aggressive) {
                reduced.removeIf(hit -> !previewFormat(hit.symbology()));
            }
            // Halving a Japan Post code twice can produce a spurious EAN-13 6111111111111.
            reduced.removeIf(ScanFrame::repetitiveRetail);
            return reduced.isEmpty() ? List.of() : moved(reduced, small.toSource(), 0, 0);
        }
    }

    // A reduced Data Matrix can hide a retail code on the same pack. A Micro QR on the
    // reduced image can be a false read of a larger QR. Leave both to the full frame.
    private static boolean previewFormat(Symbology format) {
        return Scan.retail(format) || format == Symbology.CODE_128 || format == Symbology.CODE_39
                || format == Symbology.QR_CODE;
    }

    /** {@code hits} with their corners mapped by {@code map} and shifted by ({@code dx}, {@code dy}). */
    static List<BarcodeHit> moved(List<BarcodeHit> hits, PixelMap map, int dx, int dy) {
        List<BarcodeHit> out = new ArrayList<>(hits.size());
        for (BarcodeHit hit : hits) {
            List<ImagePoint> corners = new ArrayList<>(hit.corners().size());
            for (ImagePoint point : hit.corners()) {
                ImagePoint p = map.toSource(point.x(), point.y());
                corners.add(new ImagePoint(p.x() + dx, p.y() + dy));
            }
            out.add(new BarcodeHit(hit.text(), hit.symbology(), corners, hit.orientationDegrees(),
                    hit.confidence(), hit.attempt(), hit.bytes(), hit.addOn(), hit.details()));
        }
        return out;
    }

    /** An EAN-13 or UPC-A with one digit five times or more in either half. */
    private static boolean repetitiveRetail(BarcodeHit hit) {
        if (hit.symbology() != Symbology.EAN_13 && hit.symbology() != Symbology.UPC_A) {
            return false;
        }
        String text = hit.text().length() == 12 ? "0" + hit.text() : hit.text();
        for (String half : new String[]{text.substring(1, 7), text.substring(7)}) {
            int[] count = new int[10];
            for (int i = 0; i < half.length(); i++) {
                if (++count[half.charAt(i) - '0'] >= 5) {
                    return true;
                }
            }
        }
        return false;
    }

    static long pixels(GrayU8 gray) {
        return (long) gray.width * gray.height;
    }
}
