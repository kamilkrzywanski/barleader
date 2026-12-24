// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.teavm.jso.JSExport;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;

import java.awt.image.BufferedImage;
import java.util.EnumSet;
import java.util.List;

/** The entry point behind bindings/wasm/core.js, which has checked the arguments. */
public final class WebBarcode {
    private WebBarcode() {
    }

    /** Receives one symbol; {@code corners} holds x and y in turn. */
    @JSFunctor
    public interface Hit extends JSObject {
        void accept(String format, String text, byte[] raw, int orientation, double confidence, double[] corners);
    }

    public static void main(String[] args) {
        // TeaVM needs a main class. The module only exports read.
    }

    /**
     * Reads one byte of luminance a pixel, or four bytes, RGBA, as a canvas holds them.
     * Returns the number of symbols, or -1 when an option or a format name is not known.
     */
    @JSExport
    public static int read(byte[] pixels, int width, int height, String mode, String formats, boolean all,
                           int timeout, Hit result) {
        ReadOptions options;
        try {
            options = switch (mode) {
                case "quick" -> ReadOptions.quick();
                case "fast" -> ReadOptions.fast();
                case "aggressive" -> ReadOptions.aggressive();
                default -> throw new IllegalArgumentException();
            };
            if (!formats.isEmpty()) {
                var types = EnumSet.noneOf(Symbology.class);
                for (String name : formats.split(",")) {
                    types.add(Symbology.valueOf(name));
                }
                options = options.symbologies(types);
            }
            if (timeout > 0) {
                options = options.timeBudgetMillis(timeout);
            }
        } catch (IllegalArgumentException invalid) {
            return -1;
        }
        Scan scan = new Scan(options.findAll(all), Fanout.sequential());
        List<BarcodeHit> hits;
        if (pixels.length == width * height) {
            GrayU8 gray = new GrayU8(width, height);
            System.arraycopy(pixels, 0, gray.data, 0, pixels.length);
            hits = scan.run(gray, gray);
        } else {
            hits = scan.run(argb(pixels, width, height));
        }
        for (var hit : hits) {
            double[] corners = new double[2 * hit.corners().size()];
            for (int i = 0; i < hit.corners().size(); i++) {
                corners[2 * i] = hit.corners().get(i).x();
                corners[2 * i + 1] = hit.corners().get(i).y();
            }
            result.accept(hit.symbology().name(), hit.text(), hit.bytes(), hit.orientationDegrees(),
                    hit.confidence(), corners);
        }
        return hits.size();
    }

    private static BufferedImage argb(byte[] rgba, int width, int height) {
        int[] argb = new int[width * height];
        for (int i = 0, at = 0; i < argb.length; i++, at += 4) {
            argb[i] = (rgba[at + 3] & 0xFF) << 24 | (rgba[at] & 0xFF) << 16 | (rgba[at + 1] & 0xFF) << 8 | rgba[at + 2] & 0xFF;
        }
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, width, height, argb, 0, width);
        return image;
    }
}
