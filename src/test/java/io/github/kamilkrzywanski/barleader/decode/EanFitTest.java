package io.github.kamilkrzywanski.barleader.decode;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.oned.EAN13Writer;
import io.github.kamilkrzywanski.barleader.EanAddOn;
import io.github.kamilkrzywanski.barleader.Symbology;
import io.github.kamilkrzywanski.barleader.image.BinaryBitmap;
import io.github.kamilkrzywanski.barleader.image.GrayLuminanceSource;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EanFitTest {
    /**
     * EAN-13 and UPC-A with modules of 0.9 to 2 pixels at eight phases of the bars against the
     * pixels, both ways round. The row scan reads only some of them. The fit reads at least seven
     * phases of each, all eight but where a module of exactly one pixel puts every edge on a pixel
     * centre, and never another text.
     */
    @Test
    void readsModulesOfAboutOnePixelAtEveryPhase() {
        int rowScan = 0;
        int strips = 0;
        for (String text : new String[]{"5901234123457", "4006381333931", "0012345678905"}) {
            // Twelve modules of quiet zone on each side.
            BitMatrix bars = new EAN13Writer().encode(text, BarcodeFormat.EAN_13, 1, 1, Map.of(EncodeHintType.MARGIN, 24));
            for (double module : new double[]{0.9, 1.0, 1.25, 1.5, 2.0}) {
                int read = 0;
                int turnedRead = 0;
                for (int eighth = 0; eighth < 8; eighth++) {
                    GrayU8 strip = BlurredBars.render(bars, module, eighth / 8.0);
                    strips++;
                    if (UpcEanScanner.read(BinaryBitmap.global(new GrayLuminanceSource(strip)), EnumSet.of(Symbology.EAN_13), EanAddOn.IGNORE) != null) {
                        rowScan++;
                    }
                    String at = text + " module " + module + " phase " + eighth;
                    EanFit.Found found = EanFit.read(strip);
                    if (found != null) {
                        assertEquals(text, found.text(), at);
                        assertFalse(found.upsideDown(), at);
                        assertEquals(12 * module + eighth / 8.0, found.left(), 0.75 * module + 0.5, at);
                        read++;
                    }
                    EanFit.Found turned = EanFit.read(mirror(strip));
                    if (turned != null) {
                        assertEquals(text, turned.text(), "mirrored " + at);
                        assertTrue(turned.upsideDown(), "mirrored " + at);
                        turnedRead++;
                    }
                }
                assertTrue(read >= 7 && turnedRead >= 7, text + " module " + module + ": " + read + " and " + turnedRead + " of 8");
            }
        }
        assertTrue(rowScan < strips, rowScan + " of " + strips + " strips read by the row scan");
    }

    @Test
    void checksAliasedBarsInBothDirections() {
        var bars = new EAN13Writer().encode("2900999542797", BarcodeFormat.EAN_13, 1, 1,
                Map.of(EncodeHintType.MARGIN, 24));
        // At this phase the checksum-constrained fit returns 5980929542797 on every band.
        GrayU8 strip = BlurredBars.render(bars, 0.69549367, 0.59468899);
        for (GrayU8 image : new GrayU8[]{strip, mirror(strip)}) {
            var found = PixelEan.read(image);
            assertEquals("2900999542797", found.text());
            assertEquals(image != strip, found.upsideDown());
            assertEquals(95 * 0.69549367, found.right() - found.left(), 0.25);
        }
    }

    /** Bars of random widths across 95 modules between quiet zones fit no EAN-13 well enough to be returned. */
    @Test
    void returnsNothingForBarsThatAreNoSymbol() {
        Random random = new Random(13);
        for (int trial = 0; trial < 100; trial++) {
            BitMatrix bars = new BitMatrix(143, 1);
            int x = 24;
            boolean bar = true;
            while (x < 119) {
                int width = 1 + random.nextInt(4);
                if (bar) {
                    bars.setRegion(x, 0, Math.min(width, 119 - x), 1);
                }
                x += width;
                bar = !bar;
            }
            assertNull(EanFit.read(BlurredBars.render(bars, 1.0, 0.3)), "trial " + trial);
        }
    }

    /** Its bands, spans and directions side by side on a pool, the fit returns what it returns one after another, read or not. */
    @Test
    void sideBySideFitsWhatOneAfterAnotherFits() {
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        java.util.function.Consumer<java.util.List<Runnable>> runAll = tasks -> {
            // As the reader's own pool does, the waiting thread runs what no thread has started, so
            // pieces that run pieces of their own cannot all wait on work queued behind them.
            java.util.List<java.util.concurrent.FutureTask<Void>> futures = new java.util.ArrayList<>();
            for (Runnable task : tasks) {
                java.util.concurrent.FutureTask<Void> future = new java.util.concurrent.FutureTask<>(task, null);
                pool.execute(future);
                futures.add(future);
            }
            for (java.util.concurrent.FutureTask<Void> future : futures) {
                future.run();
                try {
                    future.get();
                } catch (Exception exception) {
                    throw new IllegalStateException(exception);
                }
            }
        };
        try {
            int read = 0;
            for (String text : new String[]{"5901234123457", "0012345678905"}) {
                BitMatrix bars = new EAN13Writer().encode(text, BarcodeFormat.EAN_13, 1, 1, Map.of(EncodeHintType.MARGIN, 24));
                for (double module : new double[]{0.9, 1.25, 2.0}) {
                    for (int eighth = 0; eighth < 8; eighth += 3) {
                        GrayU8 strip = BlurredBars.render(bars, module, eighth / 8.0);
                        for (GrayU8 image : new GrayU8[]{strip, mirror(strip)}) {
                            EanFit.Found inTurn = EanFit.read(image);
                            assertEquals(inTurn, EanFit.read(new StripBands(image), runAll), text + " module " + module + " phase " + eighth);
                            read += inTurn == null ? 0 : 1;
                        }
                    }
                }
            }
            assertTrue(read >= 30, read + " read");
        } finally {
            pool.shutdown();
        }
    }

    private static GrayU8 mirror(GrayU8 strip) {
        GrayU8 out = new GrayU8(strip.width, strip.height);
        for (int y = 0; y < strip.height; y++) {
            for (int x = 0; x < strip.width; x++) {
                out.set(strip.width - 1 - x, y, strip.get(x, y));
            }
        }
        return out;
    }
}
