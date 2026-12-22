package io.github.kamilkrzywanski.barleader;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;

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
            for (ReadOptions options : List.of(all, all.findAll(false), all.findAll(false).mode(DecodeMode.AGGRESSIVE))) {
                List<BarcodeHit> hits = BarcodeReader.sequential().read(page, options);
                assertEquals(List.of("4000492512476"), hits.stream().map(BarcodeHit::text).toList(), "angle " + angle);
            }
        }
    }

    @Test
    void singleResultKeepsANumberSystemOneUpcE() {
        BufferedImage page = BarcodeWriter.encode(BarcodeType.UPC_E, "10004924")
                .toImage(4, RenderOptions.defaults().humanReadable(false).barHeight(60));
        for (ReadOptions mode : List.of(ReadOptions.quick(), ReadOptions.fast(), ReadOptions.aggressive())) {
            ReadOptions options = mode.symbologies(Symbology.EAN_13, Symbology.UPC_E).timeBudgetMillis(Long.MAX_VALUE);
            List<BarcodeHit> hits = BarcodeReader.parallel().read(page, options);
            assertEquals(List.of("10004924"), hits.stream().map(BarcodeHit::text).toList());
            assertEquals(Symbology.UPC_E, hits.get(0).symbology());
        }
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
