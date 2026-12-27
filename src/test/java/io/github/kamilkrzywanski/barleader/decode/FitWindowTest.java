package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static io.github.kamilkrzywanski.barleader.decode.GrayProfile.STEP;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FitWindowTest {
    @Test
    void slantedProfileExcludesSamplesJustOutsideTheStrip() {
        GrayU8 strip = new GrayU8(3, 3);
        for (int y = 0; y < 3; y++) {
            for (int x = 0; x < 3; x++) {
                strip.set(x, y, 10 + 40 * y + 10 * x);
            }
        }
        double[] profile = GrayProfile.profile(strip, 1, 1, 0.25);
        assertEquals(71.25, profile[0]);
        assertEquals(60, profile[4]);
        assertEquals(46.25, profile[7]);
    }

    @Test
    void shrinkingAfterAStopPatternDiscardsUnusedRowsAndSamples() {
        double[] profile = new Random(128).doubles(400, 0, 255).toArray();
        FitWindow window = new FitWindow(profile);
        for (int modules : new int[]{3, 11, 13, 5, 10, 7, 3}) {
            boolean ean = modules <= 10;
            double width = modules / 4.0;
            boolean[] dark = new boolean[modules + (ean ? 2 : 1)];
            FitWindow fresh = new FitWindow(profile);
            assertFalse(window.ean(-1, width, 0.8, 3));
            assertFalse(window.code128(profile.length * STEP, width, 0.8, 11));
            for (FitWindow target : new FitWindow[]{fresh, window}) {
                assertTrue(ean ? target.ean(7, width, 0.8, modules) : target.code128(7, width, 0.8, modules));
            }
            assertEquals(Double.POSITIVE_INFINITY, window.cost(dark));
            for (int i = 0; i < dark.length; i += 2) {
                dark[i] = true;
                assertEquals(fresh.cost(dark), window.cost(dark));
            }
        }
    }

    @Test
    void fitsDarkBarsIncludingTheNeighbouringModules() {
        double[] profile = new double[200];
        FitWindow window = new FitWindow(profile);
        for (boolean ean : new boolean[]{true, false}) {
            int modules = ean ? 7 : 11;
            boolean[] dark = new boolean[modules + (ean ? 2 : 1)];
            dark[0] = dark[3] = dark[dark.length - 1] = true;
            Arrays.fill(profile, 200);
            for (int j = 0; j < dark.length; j++) {
                if (dark[j]) {
                    double left = 5 + (j - (ean ? 1 : 0)) * 1.5;
                    for (int i = 0; i < profile.length; i++) {
                        double x = left - i * STEP;
                        profile[i] -= 140 * (GrayProfile.phi(x + 1.5) - GrayProfile.phi(x));
                    }
                }
            }
            assertTrue(ean ? window.ean(5, 1.5, 1, modules) : window.code128(5, 1.5, 1, modules));
            assertEquals(0, window.cost(dark), 1e-10);
            dark[3] = false;
            assertTrue(window.cost(dark) > 0.1);
        }
    }
}
