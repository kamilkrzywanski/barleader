/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.eval;

import io.github.kamilkrzywanski.barleader.Barcode;
import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.BarcodeType;
import io.github.kamilkrzywanski.barleader.BarcodeWriter;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.Symbology;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

/** Seeded false-read search. Each output row is independent of the order in which the seeds run. */
public final class LabelReplay {
    private static final int TURN = 1, BLUR = 2, NOISE = 4, CLIP = 8, TILT = 16, DAMAGE = 32, JPEG = 64;
    static final int ALL = 127;
    static final int SIDE = 288;

    record Frame(byte[] pixels, Barcode label) {
        boolean matches(Symbology type, String text) {
            if (label == null) {
                return false;
            }
            if (label.type() == BarcodeType.UPC_A && type == Symbology.EAN_13) {
                return text.equals("0" + label.text());
            }
            return type.name().equals(label.type().name()) && text.equals(label.text());
        }
    }

    private static Barcode label(int seed, Random random) {
        String digits = Long.toString(100_000_000_000L + random.nextLong(900_000_000_000L));
        return switch (seed % 6) {
            case 0 -> BarcodeWriter.encode(BarcodeType.EAN_13, digits);
            case 1 -> BarcodeWriter.encode(BarcodeType.UPC_A, digits.substring(1));
            case 2 -> BarcodeWriter.encode(BarcodeType.ITF, digits);
            case 3 -> BarcodeWriter.encode(BarcodeType.CODE_128, digits);
            case 4 -> BarcodeWriter.encode(BarcodeType.EAN_8, digits.substring(0, 7));
            default -> null;
        };
    }

    static Frame frame(int seed, int mask) {
        Random random = new Random(15485863L * seed + 17);
        Barcode label = label(seed, random);
        int width = label == null ? 95 : label.width();
        boolean[] bars = new boolean[width];
        for (int i = 0; i < width; i++) {
            bars[i] = label == null ? random.nextBoolean() : label.isDark(i, 0);
        }
        double pitch = 1.15 + random.nextDouble() * 1.25;
        double angle = random.nextDouble() * StrictMath.PI;
        double cos = (mask & TURN) == 0 ? 1 : StrictMath.cos(angle);
        double sin = (mask & TURN) == 0 ? 0 : StrictMath.sin(angle);
        double sigma = pitch * (0.25 + 0.85 * random.nextDouble());
        double tilt = random.nextDouble() * 0.003 - 0.0015;
        int clip = Math.max(0, random.nextInt(48) - 24);
        int scratch = random.nextInt(width);
        int noise = random.nextInt(24) + 1;
        int radius = (mask & BLUR) == 0 ? 0 : (int) StrictMath.ceil(3 * sigma);
        double[] weights = new double[2 * radius + 1];
        double sum = 0;
        for (int i = -radius; i <= radius; i++) {
            sum += weights[i + radius] = StrictMath.exp(-0.5 * i * i / (sigma * sigma));
        }
        byte[] pixels = new byte[SIDE * SIDE];
        for (int y = 0; y < SIDE; y++) {
            for (int x = 0; x < SIDE; x++) {
                double u = (x - SIDE / 2) * cos + (y - SIDE / 2) * sin;
                double v = (y - SIDE / 2) * cos - (x - SIDE / 2) * sin;
                double module = pitch * (1 + ((mask & TILT) == 0 ? 0 : tilt * v));
                double ink = 0;
                if (Math.abs(v) < 36) {
                    for (int i = -radius; i <= radius; i++) {
                        int k = (int) StrictMath.floor((u + i) / module + width * 0.5);
                        if (k >= 0 && k < width && bars[k] && ((mask & CLIP) == 0 || k + clip < width)
                                && ((mask & DAMAGE) == 0 || Math.abs(k - scratch - v / 4) > 1)) {
                            ink += weights[i + radius];
                        }
                    }
                }
                int delta = (mask & NOISE) == 0 ? 0 : random.nextInt(2 * noise + 1) - noise;
                pixels[y * SIDE + x] = (byte) (220 - Math.round(180 * ink / sum) + delta);
            }
        }
        return new Frame((mask & JPEG) == 0 ? pixels : jpeg(pixels), label);
    }

    private static byte[] jpeg(byte[] pixels) {
        BufferedImage image = new BufferedImage(SIDE, SIDE, BufferedImage.TYPE_BYTE_GRAY);
        image.getRaster().setDataElements(0, 0, SIDE, SIDE, pixels);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "jpg", out);
            BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(out.toByteArray()));
            return (byte[]) decoded.getRaster().getDataElements(0, 0, SIDE, SIDE, null);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<BarcodeHit> read(Frame frame) {
        return BarcodeReader.sequential().read(frame.pixels, SIDE, SIDE,
                ReadOptions.aggressive().findAll(true).timeBudgetMillis(Long.MAX_VALUE));
    }

    // Only keep a simplification if the identical unexpected format and payload survive.
    private static int reduce(int seed, int mask, BarcodeHit wrong) {
        for (int bit = 1; bit <= ALL; bit <<= 1) {
            int trial = mask & ~bit;
            if (trial != mask && read(frame(seed, trial)).stream().anyMatch(hit ->
                    hit.symbology() == wrong.symbology() && hit.text().equals(wrong.text()))) {
                mask = trial;
            }
        }
        return mask;
    }

    static String replay(int seed, int mask) {
        Frame frame = frame(seed, mask);
        String expected = frame.label == null ? "-" : frame.label.type() + "/" + frame.label.text();
        StringBuilder errors = new StringBuilder();
        boolean found = false;
        for (BarcodeHit hit : read(frame)) {
            if (frame.matches(hit.symbology(), hit.text())) {
                found = true;
            } else {
                errors.append('\t').append(hit.symbology()).append('/').append(HexFormat.of().formatHex(hit.bytes()))
                        .append('/').append(reduce(seed, mask, hit));
            }
        }
        String status = frame.label == null ? "texture" : found ? "found" : "miss";
        return seed + "\t" + mask + "\t" + expected + "\t" + status + errors;
    }

    public static void main(String[] args) {
        if (args.length < 2 || args.length > 3) {
            throw new IllegalArgumentException("Expected start count [mask]");
        }
        int start = Integer.parseInt(args[0]);
        int count = Integer.parseInt(args[1]);
        int mask = args.length == 3 ? Integer.parseInt(args[2]) : ALL;
        if (start < 0 || count < 1 || mask < 0 || mask > ALL) {
            throw new IllegalArgumentException("Expected nonnegative start, positive count and optional mask 0..127");
        }
        IntStream.range(start, Math.addExact(start, count)).parallel()
                .mapToObj(seed -> replay(seed, mask)).forEachOrdered(System.out::println);
    }
}
