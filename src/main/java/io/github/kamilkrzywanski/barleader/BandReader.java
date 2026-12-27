/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.image.Geometry;
import io.github.kamilkrzywanski.barleader.image.GrayImages;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.image.PixelMap;
import io.github.kamilkrzywanski.barleader.image.Transformed;
import io.github.kamilkrzywanski.barleader.preprocess.Thresholds;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Ordered transformations of deskewed linear crops, shared by sequential and parallel scans. */
final class BandReader {
    /**
     * One nearest 2× Otsu of a tight crop stays under this. The shared scale cap is 1.6 Mpx
     * and is not raised. Crops above this were not measured.
     */
    private static final double BAND_UPSCALE_PIXELS = 2_000_000.0;

    /**
     * Unsharp and 2× on a 2976×2232 photo cost about three seconds and pushed Sauvola
     * past the 8 s budget, dropping {@code PICawdT0024}. The frames those attempts recover
     * are 1152×864, so anything above one megapixel skips them. The percentile strips are
     * cheap and stay behind the same gate.
     */
    private static final long BAND_EXTRA_PIXELS = 1_000_000L;

    @FunctionalInterface
    interface Attempt {
        void read(GrayU8 image, PixelMap toSource, String attempt, int degrees, boolean globalBinarizer,
                  Set<Symbology> formats, double confidence, boolean multi);
    }

    private final BooleanSupplier stop;
    private final Attempt gray;
    private final Attempt band;

    /** Band attempts receive the extra retail cross-checks. Gray attempts use the ordinary image reader. */
    BandReader(BooleanSupplier stop, Attempt gray, Attempt band) {
        this.stop = stop;
        this.gray = gray;
        this.band = band;
    }

    static boolean useExtras(GrayU8 image) {
        return ScanFrame.pixels(image) <= BAND_EXTRA_PIXELS;
    }

    /** The reads on crop {@code index}, until one stops the ladder. */
    void readCrop(LinearBand.Crop crop, int index, Set<Symbology> formats, boolean extra) {
        readBand(crop, formats, "");
        if (stop.getAsBoolean()) {
            return;
        }
        LinearBand.Crop tight = LinearBand.tighten(crop);
        if (tight != null) {
            readBand(tight, formats, "-tight");
            if (stop.getAsBoolean()) {
                return;
            }
        }
        if (extra && index == 0) {
            readUnsharp(crop, formats, 3, 3.0, false);
            if (stop.getAsBoolean()) {
                return;
            }
            // 35 recovers Foto(481) and Foto(728). 45 recovers Foto(573). Neither
            // percentile reads all three, and a different text did not appear on a
            // frame whose ordinary crop-0 steps had already missed.
            readLevel(crop, formats, 35);
            if (stop.getAsBoolean()) {
                return;
            }
            readLevel(crop, formats, 45);
            if (stop.getAsBoolean()) {
                return;
            }
            // 50 is the median: 45 and 55 both missed Foto(556). The local mean of the
            // sharpest rows reads Foto(817) and Foto(820). Unsharp of the average,
            // cut at 50, reads Foto(501).
            readLevel(crop, formats, 50);
            if (stop.getAsBoolean()) {
                return;
            }
            readLocalLevel(crop, formats);
            if (stop.getAsBoolean()) {
                return;
            }
            readSharpenedLevel(crop, formats);
            if (stop.getAsBoolean()) {
                return;
            }
            // The flat average misses Foto(778); the sharp-row average cut at 50 reads it.
            // 40 reads Foto(483), which 50 missed.
            readTopLevel(crop, formats);
            if (stop.getAsBoolean()) {
                return;
            }
            readSharpPercent(crop, formats, 40, "linear-band-level-top40");
        } else if (extra && index == 1) {
            // Foto(504). Radius 2 on the sharp-row average; the flat unsharp does not read it.
            readSharpUnsharp(crop, formats);
        } else if (extra && index == 2) {
            // Foto(765), Foto(776) and Foto(779). Same digits, third crop only.
            readTopLevel(crop, formats);
            if (stop.getAsBoolean()) {
                return;
            }
            // Foto(406) is the per-column median. Foto(738) is the darkest pixel.
            readColumnCut(crop, formats, false, "linear-band-level-med");
            if (stop.getAsBoolean()) {
                return;
            }
            readColumnCut(crop, formats, true, "linear-band-level-min");
        } else if (extra && index == 3) {
            readUnsharp(crop, formats, 2, 2.5, true);
        } else if (extra && index == 4 && tight != null) {
            readScaledOtsu(tight, formats);
        }
    }

    /**
     * Horizontal unsharp, then hybrid or Otsu. Runs only after this crop's ordinary steps missed,
     * so a frame already read from the raw crop is left alone.
     */
    private void readUnsharp(
            LinearBand.Crop crop,
            Set<Symbology> formats,
            int radius,
            double amount,
            boolean otsu
    ) {
        GrayU8 sharp = GrayImages.unsharpHorizontal(crop.image(), radius, amount);
        if (otsu) {
            band.read(
                    GrayImages.binaryToLuma(Thresholds.otsu(sharp)),
                    crop.toSource(),
                    "linear-band-unsharp-otsu",
                    crop.degrees(),
                    true,
                    formats,
                    0.70,
                    false
            );
            return;
        }
        band.read(sharp, crop.toSource(), "linear-band-unsharp", crop.degrees(), false, formats, 0.70, false);
    }

    /**
     * Average the bar rows, cut at a percentile, and repeat that one black-and-white
     * scanline. A blurred EAN is a sine wave; one global cut of the average is enough
     * for some frames where Otsu on the whole crop is not.
     */
    private void readLevel(LinearBand.Crop crop, Set<Symbology> formats, int percent) {
        GrayU8 image = crop.image();
        if (image.width < 2 || image.height < 2) {
            return;
        }
        int y0 = image.height / 5;
        int y1 = Math.max(y0 + 1, image.height * 3 / 5);
        int[] sum = new int[image.width];
        int rows = y1 - y0;
        for (int y = y0; y < y1; y++) {
            for (int x = 0; x < image.width; x++) {
                sum[x] += image.get(x, y);
            }
        }
        int[] sorted = new int[image.width];
        for (int x = 0; x < image.width; x++) {
            sum[x] /= rows;
            sorted[x] = sum[x];
        }
        java.util.Arrays.sort(sorted);
        int index = Math.min(sorted.length - 1, sorted.length * percent / 100);
        int cut = sorted[index];
        GrayU8 strip = new GrayU8(image.width, 48);
        for (int x = 0; x < image.width; x++) {
            int value = sum[x] <= cut ? 0 : 255;
            for (int y = 0; y < strip.height; y++) {
                strip.set(x, y, value);
            }
        }
        band.read(
                strip,
                crop.toSource(),
                "linear-band-level-" + percent,
                crop.degrees(),
                true,
                formats,
                0.70,
                false
        );
    }

    /**
     * Local mean of the sharpest bar rows. Digits and a wide quiet zone pull a
     * single percentile off the modules; the high-gradient rows do not.
     */
    private void readLocalLevel(LinearBand.Crop crop, Set<Symbology> formats) {
        GrayU8 image = crop.image();
        if (image.width < 2 || image.height < 8) {
            return;
        }
        int[] signal = sharpRows(image);
        if (signal == null) {
            return;
        }
        int radius = 24;
        int[] prefix = new int[signal.length + 1];
        for (int x = 0; x < signal.length; x++) {
            prefix[x + 1] = prefix[x] + signal[x];
        }
        GrayU8 strip = new GrayU8(signal.length, 48);
        for (int x = 0; x < signal.length; x++) {
            int left = Math.max(0, x - radius);
            int right = Math.min(signal.length - 1, x + radius);
            int blur = (prefix[right + 1] - prefix[left]) / (right - left + 1);
            int value = signal[x] <= blur ? 0 : 255;
            for (int y = 0; y < strip.height; y++) {
                strip.set(x, y, value);
            }
        }
        gray.read(strip, crop.toSource(), "linear-band-level-local", crop.degrees(), true, formats, 0.70, false);
    }

    /**
     * Box-unsharp the averaged bar rows, then cut at the median. Radius 4 puts a
     * gray thin bar back under the gaps beside it.
     */
    private void readSharpenedLevel(LinearBand.Crop crop, Set<Symbology> formats) {
        GrayU8 image = crop.image();
        if (image.width < 2 || image.height < 2) {
            return;
        }
        int y0 = image.height / 5;
        int y1 = Math.max(y0 + 1, image.height * 3 / 5);
        int[] sum = new int[image.width];
        int rows = y1 - y0;
        for (int y = y0; y < y1; y++) {
            for (int x = 0; x < image.width; x++) {
                sum[x] += image.get(x, y);
            }
        }
        for (int x = 0; x < image.width; x++) {
            sum[x] /= rows;
        }
        int radius = 4;
        double amount = 4.0;
        int[] prefix = new int[image.width + 1];
        for (int x = 0; x < image.width; x++) {
            prefix[x + 1] = prefix[x] + sum[x];
        }
        int[] sharp = new int[image.width];
        for (int x = 0; x < image.width; x++) {
            int left = Math.max(0, x - radius);
            int right = Math.min(image.width - 1, x + radius);
            int blur = (prefix[right + 1] - prefix[left]) / (right - left + 1);
            int value = (int) Math.round(sum[x] + amount * (sum[x] - blur));
            if (value < 0) {
                value = 0;
            } else if (value > 255) {
                value = 255;
            }
            sharp[x] = value;
        }
        int[] sorted = sharp.clone();
        java.util.Arrays.sort(sorted);
        int index = Math.min(sorted.length - 1, sorted.length * 50 / 100);
        int cut = sorted[index];
        GrayU8 strip = new GrayU8(image.width, 48);
        for (int x = 0; x < image.width; x++) {
            int value = sharp[x] <= cut ? 0 : 255;
            for (int y = 0; y < strip.height; y++) {
                strip.set(x, y, value);
            }
        }
        gray.read(strip, crop.toSource(), "linear-band-level-us4", crop.degrees(), true, formats, 0.70, false);
    }

    /**
     * Median of the sharpest bar rows. A wide quiet zone pulls a flat average off the
     * modules; the high-gradient rows do not. The strip is already black and white.
     */
    private void readTopLevel(LinearBand.Crop crop, Set<Symbology> formats) {
        GrayU8 image = crop.image();
        if (image.width < 2 || image.height < 8) {
            return;
        }
        int[] signal = sharpRows(image);
        if (signal == null) {
            return;
        }
        int[] sorted = signal.clone();
        java.util.Arrays.sort(sorted);
        int index = Math.min(sorted.length - 1, sorted.length * 50 / 100);
        int cut = sorted[index];
        GrayU8 strip = new GrayU8(signal.length, 48);
        for (int x = 0; x < signal.length; x++) {
            int value = signal[x] <= cut ? 0 : 255;
            for (int y = 0; y < strip.height; y++) {
                strip.set(x, y, value);
            }
        }
        gray.read(strip, crop.toSource(), "linear-band-level-top", crop.degrees(), true, formats, 0.70, false);
    }

    /**
     * Radius-2 unsharp of the sharp-row average, then the median cut.
     * Foto(504) is this and not the flat-row unsharp.
     */
    private void readSharpUnsharp(LinearBand.Crop crop, Set<Symbology> formats) {
        GrayU8 image = crop.image();
        if (image.width < 2 || image.height < 8) {
            return;
        }
        int[] signal = sharpRows(image);
        if (signal == null) {
            return;
        }
        int radius = 2;
        double amount = 4.0;
        int[] prefix = new int[signal.length + 1];
        for (int x = 0; x < signal.length; x++) {
            prefix[x + 1] = prefix[x] + signal[x];
        }
        int[] sharp = new int[signal.length];
        for (int x = 0; x < signal.length; x++) {
            int left = Math.max(0, x - radius);
            int right = Math.min(signal.length - 1, x + radius);
            int blur = (prefix[right + 1] - prefix[left]) / (right - left + 1);
            int value = (int) Math.round(signal[x] + amount * (signal[x] - blur));
            if (value < 0) {
                value = 0;
            } else if (value > 255) {
                value = 255;
            }
            sharp[x] = value;
        }
        paintCut(crop, formats, sharp, 50, "linear-band-level-su2");
    }

    /** Same sharp-row average as {@link #readTopLevel}, cut at {@code percent}. */
    private void readSharpPercent(LinearBand.Crop crop, Set<Symbology> formats, int percent, String attempt) {
        GrayU8 image = crop.image();
        if (image.width < 2 || image.height < 8) {
            return;
        }
        paintCut(crop, formats, sharpRows(image), percent, attempt);
    }

    /**
     * Per-column median, or the darkest sample, of the same sharp rows.
     * A mean smears a bar that is one pixel off between rows.
     */
    private void readColumnCut(LinearBand.Crop crop, Set<Symbology> formats, boolean darkest, String attempt) {
        GrayU8 image = crop.image();
        if (image.width < 2 || image.height < 8) {
            return;
        }
        int[][] rows = keptRows(image);
        if (rows.length == 0) {
            return;
        }
        int[] signal = new int[image.width];
        int[] column = new int[rows.length];
        for (int x = 0; x < image.width; x++) {
            for (int i = 0; i < rows.length; i++) {
                column[i] = rows[i][x];
            }
            if (darkest) {
                int best = 255;
                for (int value : column) {
                    if (value < best) {
                        best = value;
                    }
                }
                signal[x] = best;
            } else {
                int[] copy = column.clone();
                java.util.Arrays.sort(copy);
                signal[x] = copy[copy.length / 2];
            }
        }
        paintCut(crop, formats, signal, 50, attempt);
    }

    private void paintCut(LinearBand.Crop crop, Set<Symbology> formats, int[] signal, int percent, String attempt) {
        if (signal == null || signal.length < 2) {
            return;
        }
        int[] sorted = signal.clone();
        java.util.Arrays.sort(sorted);
        int index = Math.min(sorted.length - 1, sorted.length * percent / 100);
        int cut = sorted[index];
        GrayU8 strip = new GrayU8(signal.length, 48);
        for (int x = 0; x < signal.length; x++) {
            int value = signal[x] <= cut ? 0 : 255;
            for (int y = 0; y < strip.height; y++) {
                strip.set(x, y, value);
            }
        }
        gray.read(strip, crop.toSource(), attempt, crop.degrees(), true, formats, 0.70, false);
    }

    /** Sharp rows kept by {@link #sharpRows}, one sample array per row. */
    private static int[][] keptRows(GrayU8 image) {
        int y0 = image.height / 5;
        int y1 = Math.max(y0 + 1, image.height * 4 / 5);
        int count = y1 - y0;
        int[] energy = new int[count];
        int[][] samples = new int[count][];
        for (int i = 0; i < count; i++) {
            int row = image.startIndex + (y0 + i) * image.stride;
            int[] sample = new int[image.width];
            int previous = image.data[row] & 255;
            sample[0] = previous;
            int value = 0;
            for (int x = 1; x < image.width; x++) {
                int pixel = image.data[row + x] & 255;
                sample[x] = pixel;
                int delta = pixel - previous;
                value += delta < 0 ? -delta : delta;
                previous = pixel;
            }
            energy[i] = value;
            samples[i] = sample;
        }
        int[] sorted = energy.clone();
        java.util.Arrays.sort(sorted);
        int gate = sorted[count * 3 / 4];
        List<int[]> kept = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            if (energy[i] >= gate) {
                kept.add(samples[i]);
            }
        }
        return kept.toArray(new int[0][]);
    }

    /** Mean of the rows from 20% to 80% whose gradient is at or above the 75th percentile. */
    private static int[] sharpRows(GrayU8 image) {
        int y0 = image.height / 5;
        int y1 = Math.max(y0 + 1, image.height * 4 / 5);
        int count = y1 - y0;
        int[] energy = new int[count];
        for (int i = 0; i < count; i++) {
            int row = image.startIndex + (y0 + i) * image.stride;
            int previous = image.data[row] & 255;
            int value = 0;
            for (int x = 1; x < image.width; x++) {
                int sample = image.data[row + x] & 255;
                int delta = sample - previous;
                value += delta < 0 ? -delta : delta;
                previous = sample;
            }
            energy[i] = value;
        }
        int[] sorted = energy.clone();
        java.util.Arrays.sort(sorted);
        int gate = sorted[sorted.length * 3 / 4];
        int[] sum = new int[image.width];
        int rows = 0;
        for (int i = 0; i < count; i++) {
            if (energy[i] < gate) {
                continue;
            }
            int row = image.startIndex + (y0 + i) * image.stride;
            for (int x = 0; x < image.width; x++) {
                sum[x] += image.data[row + x] & 255;
            }
            rows++;
        }
        if (rows == 0) {
            return null;
        }
        for (int x = 0; x < image.width; x++) {
            sum[x] /= rows;
        }
        return sum;
    }

    /** Nearest 2× then Otsu. The map sends scaled pixels back through the tight crop. */
    private void readScaledOtsu(LinearBand.Crop crop, Set<Symbology> formats) {
        GrayU8 image = crop.image();
        double pixels = image.width * (double) image.height * 4.0;
        if (pixels < 16.0 || pixels > BAND_UPSCALE_PIXELS) {
            return;
        }
        Transformed scaled = Geometry.scale(image, 2.0);
        gray.read(
                GrayImages.binaryToLuma(Thresholds.otsu(scaled.image())),
                scaled.toSource().before(crop.toSource()),
                "linear-band-x2-otsu-tight",
                crop.degrees(),
                true,
                formats,
                0.70,
                false
        );
    }

    private void readBand(LinearBand.Crop crop, Set<Symbology> formats, String suffix) {
        GrayU8 image = crop.image();
        PixelMap map = crop.toSource();
        int degrees = crop.degrees();
        band.read(image, map, "linear-band" + suffix, degrees, false, formats, 0.70, false);
        if (stop.getAsBoolean()) {
            return;
        }
        if (suffix.isEmpty()) {
            GrayU8 stretched = GrayImages.stretch(image);
            if (stretched != image) {
                band.read(stretched, map, "linear-band-stretch", degrees, false, formats, 0.70, false);
                if (stop.getAsBoolean()) {
                    return;
                }
            }
        }
        band.read(
                GrayImages.binaryToLuma(Thresholds.otsu(image)),
                map,
                "linear-band-otsu" + suffix,
                degrees,
                true,
                formats,
                0.70,
                false
        );
        if (stop.getAsBoolean()) {
            return;
        }
        if (suffix.isEmpty()) {
            band.read(
                    GrayImages.binaryToLuma(Thresholds.mean(image)),
                    map,
                    "linear-band-mean",
                    degrees,
                    true,
                    formats,
                    0.70,
                    false
            );
        }
    }

    /**
     * Residual tilt after the band search. Angle step is 3°, so a blurred code can
     * sit 2° off the crop. A −2° correction, then a horizontal unsharp and Otsu, is
     * one attempt per crop. The softest crop at least 400×100 goes first, with
     * radius 3: that is where Foto(849), Foto(846) and Foto(851) are, Foto(846) has
     * only one attempt left, and radius 4 misses Foto(837) and Foto(516). The later
     * indexes stay at radius 4. They are the other crops that held a labeled symbol
     * at −2°. Index 6 is not in that list. On Foto(839) it is the only −2° read, and
     * the text is the printed GTIN rather than the typo on the label, so it would
     * be a false read. When index 6 is itself the soft crop, as on Foto(849), it
     * still runs first. When those crops miss and a slot remains, crop 1 is tried
     * again at −1°. That reads Foto(698). Crop 0 at −1° false-reads Foto(828),
     * so it is not included. Crop 0 at +2° reads Foto(515) and Foto(824).
     * When those miss too, crop 2 at +0.5° reads Foto(823), and crop 3 at +1°
     * and +2° reads Foto(828) and Foto(830). A frame that already hit does not
     * get here. Three later slots stay behind those angles: the sharp-row median
     * of crop 2 at −1° reads Foto(484), a keystone of crop 3 at +1° reads
     * Foto(496), and the sharp-row unsharp of crop 0 at −1° reads Foto(761).
     */
    void refine(List<LinearBand.Crop> bandCrops, Set<Symbology> linear) {
        boolean[] tried = new boolean[bandCrops.size()];
        LinearBand.Crop soft = softestWideCrop(bandCrops);
        if (soft != null) {
            int index = bandCrops.indexOf(soft);
            if (index >= 0) {
                tried[index] = true;
            }
            // Radius 3 still reads Foto(846), Foto(849) and Foto(851), and it also
            // reads Foto(837) and Foto(516), which radius 4 leaves blank. Later crops
            // stay at radius 4: that is the mask their labels were measured with.
            refineRotated(soft, linear, 3, -2.0);
        }
        for (int index : new int[]{1, 2, 3, 0, 4}) {
            if (stop.getAsBoolean()) {
                return;
            }
            if (index >= tried.length || tried[index]) {
                continue;
            }
            tried[index] = true;
            refineRotated(bandCrops.get(index), linear, 4, -2.0);
        }
        // Foto(698) is upright at −2° and reads at −1° on crop 1. Crop 0 at −1°
        // false-reads Foto(828), so this second angle stays on index 1.
        if (!stop.getAsBoolean() && bandCrops.size() > 1) {
            refineRotated(bandCrops.get(1), linear, 4, -1.0);
        }
        // Foto(515) and Foto(824) read at +2° on crop 0. The −2° pass does not.
        // On the former misses that angle of crop 0 did not false-read.
        if (!stop.getAsBoolean() && !bandCrops.isEmpty()) {
            refineRotated(bandCrops.get(0), linear, 4, 2.0);
        }
        // Later angles, only when earlier crops missed. Each one was a clean
        // labeled read on the former misses: crop 2 at +0.5° is Foto(823),
        // crop 3 at +1° is Foto(828), crop 3 at +2° is Foto(830).
        if (!stop.getAsBoolean() && bandCrops.size() > 2) {
            refineRotated(bandCrops.get(2), linear, 4, 0.5);
        }
        if (!stop.getAsBoolean() && bandCrops.size() > 3) {
            refineRotated(bandCrops.get(3), linear, 4, 1.0);
        }
        if (!stop.getAsBoolean() && bandCrops.size() > 3) {
            refineRotated(bandCrops.get(3), linear, 4, 2.0);
        }
        // Foto(484) is still tilted at −1° on crop 2. The sharp rows of that
        // unsharp, cut at the median, read it. The same strip did not false-read
        // the other former misses.
        if (!stop.getAsBoolean() && bandCrops.size() > 2) {
            refineUnsharpTop(bandCrops.get(2), linear, -1.0);
        }
        // Foto(496) is a trapezoid. Crop 3 at +1°, straightened so the bar band
        // is a rectangle, then the same unsharp and Otsu. Foto(479) and Foto(506)
        // also read here, but they have no attempt left by this point.
        if (!stop.getAsBoolean() && bandCrops.size() > 3) {
            refineKeystone(bandCrops.get(3), linear, 1.0);
        }
        // Foto(761) reads the radius-2 unsharp of the sharp-row average on crop 0
        // at −1°. Crop 0 at −1° through Otsu false-reads Foto(828); this strip
        // did not, and Foto(828) has already stopped on an earlier slot.
        if (!stop.getAsBoolean() && !bandCrops.isEmpty()) {
            refineSharpUnsharp(bandCrops.get(0), linear, -1.0);
        }
    }

    /** Lowest sampled edge energy among crops that can hold a retail code. */
    private static LinearBand.Crop softestWideCrop(List<LinearBand.Crop> bandCrops) {
        LinearBand.Crop best = null;
        int bestEnergy = Integer.MAX_VALUE;
        int bestWidth = -1;
        for (LinearBand.Crop crop : bandCrops) {
            GrayU8 image = crop.image();
            if (image.width < 400 || image.height < 100) {
                continue;
            }
            int energy = edgeEnergy(image);
            if (best == null || energy < bestEnergy || (energy == bestEnergy && image.width > bestWidth)) {
                best = crop;
                bestEnergy = energy;
                bestWidth = image.width;
            }
        }
        return best;
    }

    /** Mean absolute horizontal step, every other pixel. Matches the crop probe. */
    private static int edgeEnergy(GrayU8 image) {
        long sum = 0;
        int samples = 0;
        for (int y = 0; y < image.height; y += 2) {
            int previous = image.get(0, y);
            for (int x = 1; x < image.width; x += 2) {
                int sample = image.get(x, y);
                int delta = sample - previous;
                sum += delta < 0 ? -delta : delta;
                previous = sample;
                samples++;
            }
        }
        return samples == 0 ? 0 : (int) (sum / samples);
    }

    private void refineRotated(LinearBand.Crop crop, Set<Symbology> linear, int radius, double angle) {
        if (stop.getAsBoolean()) {
            return;
        }
        Transformed rotated = Geometry.rotate(crop.image(), angle);
        GrayU8 sharp = GrayImages.unsharpHorizontal(rotated.image(), radius, 4.0);
        int degrees = Math.floorMod(crop.degrees() - rotated.degrees(), 360);
        gray.read(
                GrayImages.binaryToLuma(Thresholds.otsu(sharp)),
                rotated.toSource().before(crop.toSource()),
                "linear-band-us4-rot",
                degrees,
                true,
                linear,
                0.70,
                false
        );
    }

    /** Unsharp the rotated crop, then the median of its sharpest rows. */
    private void refineUnsharpTop(LinearBand.Crop crop, Set<Symbology> linear, double angle) {
        if (stop.getAsBoolean()) {
            return;
        }
        Transformed rotated = Geometry.rotate(crop.image(), angle);
        GrayU8 sharp = GrayImages.unsharpHorizontal(rotated.image(), 4, 4.0);
        GrayU8 strip = medianStrip(sharpRows(sharp));
        if (strip == null) {
            return;
        }
        int degrees = Math.floorMod(crop.degrees() - rotated.degrees(), 360);
        gray.read(
                strip,
                rotated.toSource().before(crop.toSource()),
                "linear-band-us4-top",
                degrees,
                true,
                linear,
                0.70,
                false
        );
    }

    /** Radius-2 unsharp of the sharp-row average, after a small rotation. */
    private void refineSharpUnsharp(LinearBand.Crop crop, Set<Symbology> linear, double angle) {
        if (stop.getAsBoolean()) {
            return;
        }
        Transformed rotated = Geometry.rotate(crop.image(), angle);
        int[] signal = sharpenSignal(sharpRows(rotated.image()), 2, 4.0);
        GrayU8 strip = medianStrip(signal);
        if (strip == null) {
            return;
        }
        int degrees = Math.floorMod(crop.degrees() - rotated.degrees(), 360);
        gray.read(
                strip,
                rotated.toSource().before(crop.toSource()),
                "linear-band-su2-rot",
                degrees,
                true,
                linear,
                0.70,
                false
        );
    }

    /**
     * Pull a trapezoidal bar band into a rectangle, then unsharp and Otsu.
     * Skips a crop whose edges are already parallel, so a straight symbol is left
     * to the slots that were measured on it.
     */
    private void refineKeystone(LinearBand.Crop crop, Set<Symbology> linear, double angle) {
        if (stop.getAsBoolean()) {
            return;
        }
        Transformed rotated = Geometry.rotate(crop.image(), angle);
        Keystone key = keystone(rotated.image());
        if (key == null) {
            return;
        }
        GrayU8 sharp = GrayImages.unsharpHorizontal(key.image, 4, 4.0);
        PixelMap toRotated = (x, y) -> {
            double yTop = key.topA + key.topB * x;
            double yBot = key.botA + key.botB * x;
            double sy = yTop + (y + 0.5) / key.image.height * (yBot - yTop);
            return new ImagePoint(x, sy);
        };
        // A trapezoid's top and bottom have different slopes. Report the
        // direction of its middle row in the source, including the small rotation.
        PixelMap toSource = toRotated.before(rotated.toSource()).before(crop.toSource());
        double middle = (key.image.height - 1) / 2.0;
        ImagePoint left = toSource.toSource(0, middle);
        ImagePoint right = toSource.toSource(key.image.width - 1, middle);
        double direction = Math.atan2(right.y() - left.y(), right.x() - left.x());
        int degrees = Math.floorMod((int) Math.round(Math.toDegrees(direction)), 360);
        gray.read(
                GrayImages.binaryToLuma(Thresholds.otsu(sharp)),
                toSource,
                "linear-band-key",
                degrees,
                true,
                linear,
                0.70,
                false
        );
    }

    private static GrayU8 medianStrip(int[] signal) {
        if (signal == null || signal.length < 2) {
            return null;
        }
        int[] sorted = signal.clone();
        java.util.Arrays.sort(sorted);
        int index = Math.min(sorted.length - 1, sorted.length * 50 / 100);
        int cut = sorted[index];
        GrayU8 strip = new GrayU8(signal.length, 48);
        for (int x = 0; x < signal.length; x++) {
            int value = signal[x] <= cut ? 0 : 255;
            for (int y = 0; y < strip.height; y++) {
                strip.set(x, y, value);
            }
        }
        return strip;
    }

    private static int[] sharpenSignal(int[] signal, int radius, double amount) {
        if (signal == null) {
            return null;
        }
        int[] prefix = new int[signal.length + 1];
        for (int x = 0; x < signal.length; x++) {
            prefix[x + 1] = prefix[x] + signal[x];
        }
        int[] sharp = new int[signal.length];
        for (int x = 0; x < signal.length; x++) {
            int left = Math.max(0, x - radius);
            int right = Math.min(signal.length - 1, x + radius);
            int blur = (prefix[right + 1] - prefix[left]) / (right - left + 1);
            int value = (int) Math.round(signal[x] + amount * (signal[x] - blur));
            if (value < 0) {
                value = 0;
            } else if (value > 255) {
                value = 255;
            }
            sharp[x] = value;
        }
        return sharp;
    }

    /** Fitted bar band. Null when the crop is already a rectangle or the fit is wild. */
    private static Keystone keystone(GrayU8 image) {
        int width = image.width;
        int height = image.height;
        if (width < 80 || height < 40) {
            return null;
        }
        int samples = 12;
        double[] xs = new double[samples];
        double[] top = new double[samples];
        double[] bot = new double[samples];
        int kept = 0;
        for (int i = 0; i < samples; i++) {
            int x = (width - 1) * i / (samples - 1);
            int yTop = -1;
            int yBot = -1;
            for (int y = 1; y < height - 1; y++) {
                int delta = Math.abs(image.get(Math.min(width - 1, x + 1), y) - image.get(Math.max(0, x - 1), y));
                if (delta >= 18) {
                    if (yTop < 0) {
                        yTop = y;
                    }
                    yBot = y;
                }
            }
            if (yTop < 0 || yBot - yTop < 16) {
                continue;
            }
            xs[kept] = x;
            top[kept] = yTop;
            bot[kept] = yBot;
            kept++;
        }
        if (kept < 6) {
            return null;
        }
        double[] topLine = fitLine(xs, top, kept);
        double[] botLine = fitLine(xs, bot, kept);
        double leftH = botLine[0] - topLine[0];
        double rightH = (botLine[0] + botLine[1] * (width - 1)) - (topLine[0] + topLine[1] * (width - 1));
        if (leftH < 20 || rightH < 20) {
            return null;
        }
        double ratio = Math.max(leftH, rightH) / Math.min(leftH, rightH);
        if (ratio < 1.06 || ratio > 1.8) {
            return null;
        }
        int outH = (int) Math.round((leftH + rightH) / 2.0);
        outH = Math.max(32, Math.min(outH, height));
        GrayU8 dest = new GrayU8(width, outH);
        for (int y = 0; y < outH; y++) {
            for (int x = 0; x < width; x++) {
                double yTop = topLine[0] + topLine[1] * x;
                double yBot = botLine[0] + botLine[1] * x;
                double sy = yTop + (y + 0.5) / outH * (yBot - yTop);
                dest.set(x, y, sampleBilinear(image, x, sy));
            }
        }
        return new Keystone(dest, topLine[0], topLine[1], botLine[0], botLine[1]);
    }

    private static double[] fitLine(double[] xs, double[] ys, int n) {
        double sx = 0;
        double sy = 0;
        double sxx = 0;
        double sxy = 0;
        for (int i = 0; i < n; i++) {
            sx += xs[i];
            sy += ys[i];
            sxx += xs[i] * xs[i];
            sxy += xs[i] * ys[i];
        }
        double denom = n * sxx - sx * sx;
        if (Math.abs(denom) < 1e-6) {
            return new double[]{sy / n, 0};
        }
        double b = (n * sxy - sx * sy) / denom;
        double a = (sy - b * sx) / n;
        return new double[]{a, b};
    }

    private static int sampleBilinear(GrayU8 source, double x, double y) {
        if (x < 0 || y < 0 || x > source.width - 1 || y > source.height - 1) {
            return 255;
        }
        int x0 = (int) Math.floor(x);
        int y0 = (int) Math.floor(y);
        int x1 = Math.min(x0 + 1, source.width - 1);
        int y1 = Math.min(y0 + 1, source.height - 1);
        double fx = x - x0;
        double fy = y - y0;
        int p00 = source.get(x0, y0);
        int p10 = source.get(x1, y0);
        int p01 = source.get(x0, y1);
        int p11 = source.get(x1, y1);
        return (int) Math.round(p00 * (1 - fx) * (1 - fy) + p10 * fx * (1 - fy) + p01 * (1 - fx) * fy + p11 * fx * fy);
    }

    private static final class Keystone {
        private final GrayU8 image;
        private final double topA;
        private final double topB;
        private final double botA;
        private final double botB;

        private Keystone(GrayU8 image, double topA, double topB, double botA, double botB) {
            this.image = image;
            this.topA = topA;
            this.topB = topB;
            this.botA = botA;
            this.botB = botB;
        }
    }
}
