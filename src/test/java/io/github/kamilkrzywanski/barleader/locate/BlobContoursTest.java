/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate;

import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.image.GrayU8;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The blobs found with a bit a pixel seen and a growing queue are those of the search with a frame of each, point for point and in order. */
class BlobContoursTest {
    @Test
    void blobsAreThoseOfTheFrameWideSearch() {
        Random random = new Random(13);
        for (int k = 0; k < 40; k++) {
            int width = 1 + random.nextInt(260);
            int height = 1 + random.nextInt(200);
            GrayU8 binary = new GrayU8(width, height);
            int blots = random.nextInt(40);
            for (int b = 0; b < blots; b++) {
                int cx = random.nextInt(width);
                int cy = random.nextInt(height);
                int r = 1 + random.nextInt(Math.max(1, Math.min(width, height) / 2));
                for (int y = Math.max(0, cy - r); y < Math.min(height, cy + r); y++) {
                    for (int x = Math.max(0, cx - r); x < Math.min(width, cx + r); x++) {
                        if ((x - cx) * (x - cx) + (y - cy) * (y - cy) < r * r && random.nextInt(10) != 0) {
                            binary.set(x, y, 1);
                        }
                    }
                }
            }
            for (int minPoints : new int[]{1, 20, 80}) {
                List<ImagePoint[]> expected = frameWide(binary, minPoints);
                List<ImagePoint[]> actual = BlobContours.external(binary, minPoints);
                assertEquals(expected.size(), actual.size(), width + "x" + height);
                for (int i = 0; i < expected.size(); i++) {
                    assertEquals(List.of(expected.get(i)), List.of(actual.get(i)), width + "x" + height + " blob " + i);
                }
            }
        }
    }

    /** The search as it was, with a boolean and two ints a pixel of the frame. */
    private static List<ImagePoint[]> frameWide(GrayU8 binary, int minPoints) {
        int width = binary.width;
        int height = binary.height;
        boolean[] seen = new boolean[width * height];
        int[] qx = new int[width * height];
        int[] qy = new int[width * height];
        List<ImagePoint[]> blobs = new ArrayList<>();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int start = y * width + x;
                if (seen[start] || binary.get(x, y) != 1) {
                    continue;
                }
                int head = 0;
                int tail = 0;
                qx[tail] = x;
                qy[tail] = y;
                tail++;
                seen[start] = true;
                List<ImagePoint> edge = new ArrayList<>();
                while (head < tail) {
                    int cx = qx[head];
                    int cy = qy[head];
                    head++;
                    boolean boundary = false;
                    for (int dy = -1; dy <= 1; dy++) {
                        int ny = cy + dy;
                        for (int dx = -1; dx <= 1; dx++) {
                            if (dx == 0 && dy == 0) {
                                continue;
                            }
                            int nx = cx + dx;
                            if (nx < 0 || ny < 0 || nx >= width || ny >= height || binary.get(nx, ny) != 1) {
                                boundary = true;
                                continue;
                            }
                            int index = ny * width + nx;
                            if (!seen[index]) {
                                seen[index] = true;
                                qx[tail] = nx;
                                qy[tail] = ny;
                                tail++;
                            }
                        }
                    }
                    if (boundary) {
                        edge.add(new ImagePoint(cx, cy));
                    }
                }
                if (edge.size() >= minPoints) {
                    blobs.add(edge.toArray(new ImagePoint[0]));
                }
            }
        }
        blobs.sort(Comparator.comparingInt((ImagePoint[] points) -> points.length).reversed());
        return blobs;
    }
}
