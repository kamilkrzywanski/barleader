package io.github.kamilkrzywanski.barleader;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Measured false reads on Arte-Lab Medium Barcode 1D. The photographs are EAN-13
 * frames. Three blurry Dataset2 shots used to come back as a PDF417 run of
 * {@code A}, and {@code Foto(573).jpg} used to come back as a short Data Matrix.
 * The printed Data Matrix symbols in Dataset1 are a different case and stay; fast mode without
 * findAll returns the EAN-13 beside them first.
 *
 * <p>The photographs are copied under {@code src/test/resources/artelab} with the
 * Arte-Lab readme (CC BY 3.0), so this runs without the {@code datasets} submodule.
 */
class ArteLabFalsePositiveTest {
    private static final Path ROOT = root();

    private static Path root() {
        try {
            return Path.of(ArteLabFalsePositiveTest.class.getResource("/artelab").toURI());
        } catch (URISyntaxException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @Test
    void blurryEanFramesDoNotInventPdf417OrDataMatrix() throws IOException {
        assertRetailOrEmpty("Dataset2/Foto(480).jpg");
        assertRetailOrEmpty("Dataset2/Foto(515).jpg");
        assertRetailOrEmpty("Dataset2/Foto(573).jpg");
    }

    /**
     * The false PDF417 used to stop the ladder before illumination read this EAN-13; the
     * candidates, now read before the variants, read it first: a second look at the lines of its
     * box without their slow shading, before the patches of bars. Without a time budget, as in the
     * snapshot: the first read of a cold JVM takes about 3 s here, past the 2.5 s of fast mode, so
     * with it the result depended on which tests ran before.
     */
    @Test
    void foto542KeepsTheEanOnceTheFalsePdf417IsGone() throws IOException {
        BufferedImage image = ImageIO.read(ROOT.resolve("Dataset2/Foto(542).jpg").toFile());
        List<BarcodeHit> hits = new BarcodeReader().read(image, ReadOptions.fast().timeBudgetMillis(Long.MAX_VALUE));
        assertEquals(1, hits.size());
        assertEquals(Symbology.EAN_13, hits.get(0).symbology());
        assertEquals("8002205319804", hits.get(0).text());
        assertEquals("scan-line-highpass", hits.get(0).attempt());
    }

    @Test
    void printedDataMatrixBesideTheEanStays() throws IOException {
        assertDataMatrix("Dataset1/05102009161.jpg", "372260C");
        assertDataMatrix("Dataset1/05102009162.jpg", "372260C");
        assertDataMatrix("Dataset1/05102009163.jpg", "372260C");
        assertDataMatrix("Dataset1/05102009132.jpg", "2A127693515");
    }

    private static void assertRetailOrEmpty(String relative) throws IOException {
        String label = Files.readString(ROOT.resolve(relative + ".txt")).trim();
        BufferedImage image = ImageIO.read(ROOT.resolve(relative).toFile());
        BarcodeReader reader = new BarcodeReader();
        List<BarcodeHit> hits = reader.read(image, ReadOptions.fast());
        if (hits.isEmpty()) {
            hits = reader.read(image, ReadOptions.aggressive());
        }
        if (hits.isEmpty()) {
            return;
        }
        assertEquals(1, hits.size(), relative);
        BarcodeHit hit = hits.get(0);
        assertTrue(
                hit.symbology() == Symbology.EAN_13 || hit.symbology() == Symbology.UPC_A,
                relative + " " + hit.symbology() + " " + hit.attempt()
        );
        boolean exact = label.equals(hit.text());
        boolean upcA = label.startsWith("0") && label.substring(1).equals(hit.text());
        assertTrue(exact || upcA, relative + " expected " + label + " got " + hit.text());
    }

    /**
     * The printed Data Matrix is a real symbol: with findAll it is read beside the labelled EAN-13,
     * which fast mode without findAll returns first, as it reads the EAN/UPC of the original before
     * the matrix symbols.
     */
    private static void assertDataMatrix(String relative, String text) throws IOException {
        String label = Files.readString(ROOT.resolve(relative + ".txt")).trim();
        BufferedImage image = ImageIO.read(ROOT.resolve(relative).toFile());
        BarcodeReader reader = new BarcodeReader();
        List<BarcodeHit> all = reader.read(image, ReadOptions.fast().findAll(true));
        assertTrue(all.stream().anyMatch(hit -> hit.symbology() == Symbology.DATA_MATRIX && hit.text().equals(text)),
                relative + " " + all);
        List<BarcodeHit> hits = reader.read(image, ReadOptions.fast());
        assertEquals(1, hits.size(), relative);
        assertEquals(Symbology.EAN_13, hits.get(0).symbology(), relative);
        assertEquals(label, hits.get(0).text(), relative);
    }
}
