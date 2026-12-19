/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate;

import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.image.GrayU8;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * External boundaries of 8-connected foreground (pixel value 1). The point count is the number of
 * foreground pixels that touch a background pixel or the image edge. Callers that used to ask a
 * contour tracer for at least 80 points use that same cutoff.
 */
final class BlobContours {
    private BlobContours() {
    }

    static List<ImagePoint[]> external(GrayU8 binary, int minPoints) {
        int width = binary.width;
        int height = binary.height;
        // A pixel seen is a bit, and the pixels waiting are a queue that grows as the front of a blob does: a boolean
        // and two ints a pixel of the frame took 180 MB at 20 megapixels, the peak of aggressive mode. The queue hands
        // the pixels out in the order they came, so every blob keeps its points in the same order.
        long[] seen = new long[(int) (((long) width * height + 63) >>> 6)];
        int[] queue = new int[1024];
        List<ImagePoint[]> blobs = new ArrayList<>();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int start = y * width + x;
                if ((seen[start >>> 6] >>> start & 1L) != 0 || binary.get(x, y) != 1) {
                    continue;
                }
                int head = 0;
                int size = 0;
                queue[0] = start;
                size++;
                seen[start >>> 6] |= 1L << start;
                List<ImagePoint> edge = new ArrayList<>();
                while (size > 0) {
                    int at = queue[head];
                    head = (head + 1) & (queue.length - 1);
                    size--;
                    int cx = at % width;
                    int cy = at / width;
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
                            if ((seen[index >>> 6] >>> index & 1L) == 0) {
                                seen[index >>> 6] |= 1L << index;
                                if (size == queue.length) {
                                    queue = grown(queue, head);
                                    head = 0;
                                }
                                queue[(head + size) & (queue.length - 1)] = index;
                                size++;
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

    /** {@code queue}, full from {@code head} round to it, in an array twice as long from index 0. */
    private static int[] grown(int[] queue, int head) {
        int[] out = new int[queue.length * 2];
        System.arraycopy(queue, head, out, 0, queue.length - head);
        System.arraycopy(queue, 0, out, queue.length - head, head);
        return out;
    }
}
