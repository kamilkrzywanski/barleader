package io.github.kamilkrzywanski.barleader;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SeparateRetailLabelsTest {
    @Test
    void findAllKeepsTheUpcEWhoseDigitsAlsoStartTheEan() {
        assertBothLabels(60, 300, 480);
    }

    @Test
    void aWhiteGapSeparatesShortLabelsEvenWhenTheGuardsLineUp() {
        assertBothLabels(6, 28, 58);
    }

    @Test
    void aSlantedRowThroughOneRotatedEanIsNotASeparateUpcE() {
        ReadOptions all = ReadOptions.fast().symbologies(Symbology.EAN_13, Symbology.UPC_E)
                .findAll(true).timeBudgetMillis(Long.MAX_VALUE);
        // Include a row that misses the full scan line, so intersection alone is insufficient.
        for (double angle : List.of(45.0, 60.0, 232.5)) {
            int scale = angle == 232.5 ? 5 : 4;
            int side = 170 * scale;
            BufferedImage bars = BarcodeWriter.encode(BarcodeType.EAN_13, "4000492512476")
                    .toImage(scale, RenderOptions.defaults().humanReadable(false).barHeight(angle == 45 ? 60 : 100));
            BufferedImage page = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = page.createGraphics();
            try {
                g.setColor(Color.WHITE);
                g.fillRect(0, 0, side, side);
                g.rotate(Math.toRadians(angle), side / 2, side / 2);
                g.drawImage(bars, (side - bars.getWidth()) / 2, (side - bars.getHeight()) / 2, null);
            } finally {
                g.dispose();
            }
            List<BarcodeHit> hits = BarcodeReader.sequential().read(page, all);
            assertEquals(List.of("4000492512476"), hits.stream().map(BarcodeHit::text).toList(), "angle " + angle);
        }
    }

    /** The full code is read above the cover and the UPC-E below it, on a label that is skewed too. */
    @Test
    void theHalfOfASkewedAndPartlyCoveredEanIsNotASeparateUpcE() {
        BufferedImage bars = BarcodeWriter.encode(BarcodeType.EAN_13, "4000492512476")
                .toImage(3, RenderOptions.defaults().humanReadable(false).barHeight(250));
        BufferedImage page = turned(800, 315, g -> {
            g.shear(0.25, 0);
            g.drawImage(bars, -bars.getWidth() / 2, -bars.getHeight() / 2, null);
            g.fillRect(bars.getWidth() / 2 - 60, 0, 180, bars.getHeight());
        });
        assertEquals(List.of("4000492512476"), texts(page));
    }

    /** A row at a slant is never all in the narrow gap, so no row between the labels is blank. */
    @Test
    void aNarrowGapSeparatesTurnedLabels() {
        RenderOptions options = RenderOptions.defaults().humanReadable(false).barHeight(50);
        BufferedImage ean = BarcodeWriter.encode(BarcodeType.EAN_13, "4000492512476").toImage(5, options);
        BufferedImage upcE = BarcodeWriter.encode(BarcodeType.UPC_E, "10004924").toImage(5, options);
        for (int degrees : new int[]{15, 165}) {
            BufferedImage page = turned(1500, degrees, g -> {
                g.translate(-ean.getWidth() / 2, -ean.getHeight() / 2);
                g.drawImage(ean, 0, 0, null);
                g.drawImage(upcE, 0, ean.getHeight() + 10, null);
            });
            assertEquals(List.of("10004924", "4000492512476"), texts(page), "turned by " + degrees);
        }
    }

    private static BufferedImage turned(int side, int degrees, Consumer<Graphics2D> drawing) {
        BufferedImage page = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = page.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, side, side);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.translate(side / 2, side / 2);
            g.rotate(Math.toRadians(degrees));
            drawing.accept(g);
        } finally {
            g.dispose();
        }
        return page;
    }

    private static List<String> texts(BufferedImage page) {
        ReadOptions all = ReadOptions.fast().symbologies(Symbology.EAN_13, Symbology.UPC_E)
                .findAll(true).timeBudgetMillis(Long.MAX_VALUE);
        return BarcodeReader.sequential().read(page, all).stream().map(BarcodeHit::text).sorted().toList();
    }

    private static void assertBothLabels(int height, int x, int y) {
        RenderOptions bars = RenderOptions.defaults().humanReadable(false).barHeight(height);
        BufferedImage page = new BufferedImage(800, 800, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = page.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, 800, 800);
            g.drawImage(BarcodeWriter.encode(BarcodeType.EAN_13, "4000492512476").toImage(4, bars), 20, 20, null);
            g.drawImage(BarcodeWriter.encode(BarcodeType.UPC_E, "10004924").toImage(4, bars), x, y, null);
        } finally {
            g.dispose();
        }
        ReadOptions all = ReadOptions.fast().symbologies(Symbology.EAN_13, Symbology.UPC_E)
                .findAll(true).timeBudgetMillis(Long.MAX_VALUE);
        List<BarcodeHit> hits = BarcodeReader.sequential().read(page, all);
        assertEquals(List.of("10004924", "4000492512476"), hits.stream().map(BarcodeHit::text).sorted().toList());
    }
}
