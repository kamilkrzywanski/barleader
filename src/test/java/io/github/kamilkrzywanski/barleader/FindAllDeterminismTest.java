package io.github.kamilkrzywanski.barleader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * With findAll a crop that a read already covers is not read: on a pool a job may look before the
 * calling thread has taken the read that covers it, and the calling thread decides again. A read on
 * a pool then returns, every time, the hits of a read on one thread.
 */
class FindAllDeterminismTest {
    private static final Path PHOTOS = Path.of("src/test/resources/artelab");

    @Test
    @Timeout(value = 5, unit = TimeUnit.MINUTES)
    void aReadOnAPoolGivesTheHitsOfAReadOnOneThread() throws IOException {
        List<Path> photos;
        try (Stream<Path> files = Files.walk(PHOTOS)) {
            photos = files.filter(p -> p.toString().endsWith(".jpg")).sorted().toList();
        }
        assertFalse(photos.isEmpty());
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            BarcodeReader sequential = BarcodeReader.sequential();
            BarcodeReader parallel = new BarcodeReader(pool);
            for (ReadOptions options : List.of(ReadOptions.fast(), ReadOptions.aggressive())) {
                ReadOptions all = options.findAll(true).timeBudgetMillis(Long.MAX_VALUE);
                for (Path photo : photos) {
                    BufferedImage image = ImageIO.read(photo.toFile());
                    List<BarcodeHit> expected = sequential.read(image, all);
                    for (int round = 0; round < 3; round++) {
                        assertEquals(expected, parallel.read(image, all), photo + " round " + round);
                    }
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
