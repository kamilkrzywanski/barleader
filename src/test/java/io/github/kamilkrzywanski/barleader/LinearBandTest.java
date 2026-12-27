package io.github.kamilkrzywanski.barleader;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.oned.EAN13Writer;
import io.github.kamilkrzywanski.barleader.image.GrayImages;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import io.github.kamilkrzywanski.barleader.image.PixelMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A 36° EAN pasted on clutter. Full-frame ±15/±30 still see the surrounding dashes,
 * so the read has to come from the deskewed band. Nothing here is added to {@code Samples.all()}.
 */
class LinearBandTest {
    private static final String GTIN = "5901234123457";

    private final BarcodeReader reader = new BarcodeReader();

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    void tiltedEanOnClutterIsReadFromTheBand() {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.MARGIN, 2);
        // Width 180 at 36° with a 28 px plate is the cell the angle ladder misses.
        // 220 px at the same angle is already rotate--30.0.
        BufferedImage symbol = MatrixToImageWriter.toBufferedImage(
                new EAN13Writer().encode(GTIN, BarcodeFormat.EAN_13, 180, 60, hints));
        BufferedImage canvas = cluttered(symbol, 36.0);
        List<BarcodeHit> hits = reader.read(canvas, ReadOptions.aggressive());
        assertEquals(1, hits.size(), String.valueOf(hits));
        BarcodeHit hit = hits.get(0);
        assertEquals(GTIN, hit.text());
        assertEquals(Symbology.EAN_13, hit.symbology());
        // From the box of the band: the lines across it, or its crop.
        assertTrue(hit.attempt().startsWith("scan-line") || hit.attempt().startsWith("linear-band"), hit.attempt());
        assertTrue(hit.orientationDegrees() >= 0, "orientation " + hit.orientationDegrees());
        assertTrue(hit.corners().size() >= 2, hit.toString());
        double centerX = canvas.getWidth() / 2.0;
        double centerY = canvas.getHeight() / 2.0;
        for (ImagePoint corner : hit.corners()) {
            double dx = corner.x() - centerX;
            double dy = corner.y() - centerY;
            assertTrue(dx * dx + dy * dy < 340.0 * 340.0, corner.toString());
        }
    }

    /** The reported angle must match where the pixel map puts the ends of the strip. */
    @Test
    void cropAnglesPointAlongTheStripInTheSource() throws Exception {
        BufferedImage symbol = MatrixToImageWriter.toBufferedImage(
                new EAN13Writer().encode(GTIN, BarcodeFormat.EAN_13, 180, 60));
        Set<String> attempts = new HashSet<>();
        for (double tilt : new double[]{-52, 36, 65}) {
            var crops = LinearBand.find(GrayImages.from(cluttered(symbol, tilt)), Fanout.sequential());
            assertTrue(crops.stream().anyMatch(crop -> Math.abs(turn(crop.degrees() - tilt)) <= 3), "tilt " + tilt);
            for (LinearBand.Crop crop : crops) {
                assertAngle(crop.image(), crop.toSource(), crop.degrees(), "crop");
            }
            BandReader.Attempt check = (image, map, attempt, degrees, global, formats, confidence, multi) -> {
                attempts.add(attempt);
                assertAngle(image, map, degrees, attempt);
            };
            new BandReader(() -> false, check, check).refine(crops, EnumSet.of(Symbology.EAN_13));
        }
        assertTrue(attempts.containsAll(Set.of("linear-band-us4-rot", "linear-band-us4-top", "linear-band-su2-rot")),
                attempts.toString());
    }

    @Test
    void trapezoidAngleIncludesTheSlopeOfItsMiddleRow() {
        GrayU8 image = new GrayU8(400, 200);
        for (int x = 0; x < image.width; x++) {
            double top = 50 + 0.15 * (x - 200);
            double bottom = 150 + 0.05 * (x - 200);
            for (int y = 0; y < image.height; y++) {
                image.set(x, y, y > top && y < bottom && (x / 2) % 2 == 0 ? 0 : 255);
            }
        }
        LinearBand.Crop crop = new LinearBand.Crop(image, PixelMap.IDENTITY, 0);
        Set<String> attempts = new HashSet<>();
        BandReader.Attempt check = (strip, map, attempt, degrees, global, formats, confidence, multi) -> {
            if (attempt.equals("linear-band-key")) {
                attempts.add(attempt);
                assertAngle(strip, map, degrees, attempt);
            }
        };
        new BandReader(() -> false, check, check).refine(List.of(crop, crop, crop, crop), EnumSet.of(Symbology.EAN_13));
        assertTrue(attempts.contains("linear-band-key"));
    }

    private static void assertAngle(GrayU8 image, PixelMap map, int degrees, String message) {
        ImagePoint left = map.toSource(0, (image.height - 1) / 2.0);
        ImagePoint right = map.toSource(image.width, (image.height - 1) / 2.0);
        double angle = Math.toDegrees(Math.atan2(right.y() - left.y(), right.x() - left.x()));
        assertEquals(0, turn(degrees - angle), 1.5, message + " at " + angle);
    }

    /** The same turn within -180..180 degrees. */
    private static double turn(double degrees) {
        return Math.IEEEremainder(degrees, 360);
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    void blankAndNoiseStayEmpty() {
        assertTrue(reader.read(filled(640, 480, 0xFFFFFF), ReadOptions.aggressive()).isEmpty());
        BufferedImage noise = filled(200, 200, 0xD0D0D0);
        Random random = new Random(1);
        for (int y = 0; y < noise.getHeight(); y++) {
            for (int x = 0; x < noise.getWidth(); x++) {
                if (random.nextDouble() < 0.08) {
                    int value = random.nextBoolean() ? 0 : 255;
                    noise.setRGB(x, y, (value << 16) | (value << 8) | value);
                }
            }
        }
        assertTrue(reader.read(noise, ReadOptions.aggressive()).isEmpty());
    }

    private static BufferedImage cluttered(BufferedImage symbol, double degrees) {
        int width = 900;
        int height = 680;
        int quiet = 28;
        BufferedImage canvas = filled(width, height, 0x303030);
        Graphics2D graphics = canvas.createGraphics();
        graphics.setColor(Color.WHITE);
        for (int y = 6; y < height; y += 11) {
            graphics.fillRect(0, y, width, 3);
        }
        AffineTransform transform = new AffineTransform();
        transform.translate(width / 2.0, height / 2.0);
        transform.rotate(Math.toRadians(degrees));
        graphics.setTransform(transform);
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.setColor(Color.WHITE);
        graphics.fillRect(
                -symbol.getWidth() / 2 - quiet,
                -symbol.getHeight() / 2 - quiet,
                symbol.getWidth() + quiet * 2,
                symbol.getHeight() + quiet * 2
        );
        graphics.drawImage(symbol, -symbol.getWidth() / 2, -symbol.getHeight() / 2, null);
        graphics.dispose();
        return canvas;
    }

    private static BufferedImage filled(int width, int height, int rgb) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(new Color(rgb));
        graphics.fillRect(0, 0, width, height);
        graphics.dispose();
        return image;
    }
}
