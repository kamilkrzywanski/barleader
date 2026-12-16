/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.cli;

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.EanAddOn;
import io.github.kamilkrzywanski.barleader.ImagePoint;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.SymbolDetails;
import io.github.kamilkrzywanski.barleader.Symbology;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;

/**
 * Reads the barcodes in image files and prints one line per symbol, or with {@code write} as the
 * first argument writes a barcode ({@link WriteCommand}), and with {@code qr} a QR Code
 * ({@link QrCommand}).
 *
 * <pre>
 * java -jar barleader.jar [options] image...
 *   --quick             the shortest ladder: the image as it is and the located linear symbols
 *   --aggressive        the full ladder: small-angle rotations, band search, thresholds
 *   --all               every symbol, not only the first
 *   --formats=A,B,...   only these symbologies, for example QR_CODE,EAN_13
 *   --addon=read        also read EAN/UPC supplements; --addon=require keeps only symbols with one
 *   --json              one JSON object per symbol
 * </pre>
 *
 * <p>Plain output is tab-separated: file, symbology, text, attempt, orientation, corners, and the
 * EAN/UPC supplement or {@code -}.
 * Tabs, line breaks and backslashes in the file name and the text are escaped as {@code \t},
 * {@code \n}, {@code \r} and {@code \\}, and the other control characters, C0, DEL and C1, as
 * {@code \xNN}: a symbol cannot send a terminal escape sequence. JSON escapes the same characters
 * as <code>&#92;uNNNN</code>. The exit code is 0 when every image had a symbol, 1 when one
 * had none, and 2 for wrong usage or an unreadable file.
 */
public final class Main {
    private Main() {
    }

    public static void main(String[] args) {
        System.exit(run(args, new PrintStream(System.out, true, StandardCharsets.UTF_8), System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length > 0 && args[0].equals("qr")) {
            return QrCommand.run(Arrays.copyOfRange(args, 1, args.length), out, err);
        }
        if (args.length > 0 && args[0].equals("write")) {
            return WriteCommand.run(Arrays.copyOfRange(args, 1, args.length), out, err);
        }
        boolean aggressive = false;
        boolean quick = false;
        boolean findAll = false;
        boolean json = false;
        EnumSet<Symbology> formats = null;
        EanAddOn addOn = EanAddOn.IGNORE;
        List<Path> files = new ArrayList<>();
        for (String arg : args) {
            if (arg.equals("-h") || arg.equals("--help")) {
                usage(out);
                return 0;
            } else if (arg.equals("--aggressive")) {
                aggressive = true;
            } else if (arg.equals("--quick")) {
                quick = true;
            } else if (arg.equals("--all")) {
                findAll = true;
            } else if (arg.equals("--json")) {
                json = true;
            } else if (arg.startsWith("--addon=")) {
                try {
                    addOn = EanAddOn.valueOf(arg.substring("--addon=".length()).toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException unknown) {
                    err.println("Unknown add-on mode: " + arg + ". Known: ignore, read, require");
                    return 2;
                }
            } else if (arg.startsWith("--formats=")) {
                formats = EnumSet.noneOf(Symbology.class);
                for (String name : arg.substring("--formats=".length()).split(",")) {
                    try {
                        formats.add(Symbology.valueOf(name.trim().toUpperCase(Locale.ROOT)));
                    } catch (IllegalArgumentException unknown) {
                        err.println("Unknown symbology: " + name + ". Known: " + EnumSet.allOf(Symbology.class));
                        return 2;
                    }
                }
            } else if (arg.startsWith("-")) {
                err.println("Unknown option: " + arg);
                usage(err);
                return 2;
            } else {
                files.add(Path.of(arg));
            }
        }
        if (files.isEmpty()) {
            usage(err);
            return 2;
        }
        ReadOptions options = aggressive ? ReadOptions.aggressive() : quick ? ReadOptions.quick() : ReadOptions.fast();
        options = options.findAll(findAll).eanAddOn(addOn);
        if (formats != null && !formats.isEmpty()) {
            options = options.symbologies(formats);
        }
        // One image at a time, as soon as possible: the variants of a read side by side.
        BarcodeReader reader = BarcodeReader.parallel();
        int status = 0;
        for (Path file : files) {
            BufferedImage image;
            try {
                image = Files.isRegularFile(file) ? ImageIO.read(file.toFile()) : null;
            } catch (IOException exception) {
                image = null;
            }
            if (image == null) {
                err.println("Cannot read an image from " + escape(file.toString()));
                status = 2;
                continue;
            }
            List<BarcodeHit> hits = reader.read(image, options);
            if (hits.isEmpty()) {
                if (!json) {
                    out.println(escape(file.toString()) + "\tNO READ");
                }
                status = Math.max(status, 1);
            }
            for (BarcodeHit hit : hits) {
                out.println(json ? json(file, hit) : tsv(file, hit));
            }
        }
        return status;
    }

    private static void usage(PrintStream stream) {
        stream.println("Usage: java -jar barleader.jar [--quick|--aggressive] [--all] [--formats=QR_CODE,EAN_13,...]"
                + " [--addon=read|require] [--json] image...");
        WriteCommand.usage(stream);
        QrCommand.usage(stream);
    }

    private static String tsv(Path file, BarcodeHit hit) {
        return escape(file.toString())
                + "\t" + hit.symbology()
                + "\t" + escape(hit.text())
                + "\t" + hit.attempt()
                + "\t" + hit.orientationDegrees()
                + "\t" + corners(hit.corners())
                + "\t" + (hit.addOn().isEmpty() ? "-" : hit.addOn());
    }

    private static String json(Path file, BarcodeHit hit) {
        StringBuilder corners = new StringBuilder("[");
        for (ImagePoint corner : hit.corners()) {
            if (corners.length() > 1) {
                corners.append(',');
            }
            corners.append('[').append(round(corner.x())).append(',').append(round(corner.y())).append(']');
        }
        corners.append(']');
        return "{\"file\":" + quote(file.toString())
                + ",\"symbology\":" + quote(hit.symbology().name())
                + ",\"text\":" + quote(hit.text())
                + (hit.addOn().isEmpty() ? "" : ",\"addOn\":" + quote(hit.addOn()))
                + details(hit.details())
                + ",\"attempt\":" + quote(hit.attempt())
                + ",\"orientation\":" + hit.orientationDegrees()
                + ",\"corners\":" + corners
                + "}";
    }

    private static String details(SymbolDetails details) {
        StringBuilder out = new StringBuilder();
        if (!details.identifier().isEmpty()) {
            out.append(",\"identifier\":").append(quote(details.identifier()));
        }
        if (!details.ecis().isEmpty()) {
            out.append(",\"ecis\":").append(details.ecis().toString().replace(" ", ""));
        }
        if (details.sequence() != null) {
            out.append(",\"sequence\":{\"index\":").append(details.sequence().index())
                    .append(",\"size\":").append(details.sequence().size())
                    .append(",\"id\":").append(quote(details.sequence().id())).append('}');
        }
        if (details.readerInitialisation()) {
            out.append(",\"readerInitialisation\":true");
        }
        return out.toString();
    }

    private static String corners(List<ImagePoint> corners) {
        if (corners.isEmpty()) {
            return "-";
        }
        StringBuilder builder = new StringBuilder();
        for (ImagePoint corner : corners) {
            if (!builder.isEmpty()) {
                builder.append(' ');
            }
            builder.append(round(corner.x())).append(',').append(round(corner.y()));
        }
        return builder.toString();
    }

    private static long round(double value) {
        return Math.round(value);
    }

    private static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '\t' -> out.append("\\t");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                default -> {
                    if (control(c)) {
                        out.append(String.format("\\x%02x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    /** C0, DEL and C1: the characters a terminal can take as the start of a control sequence. */
    private static boolean control(char c) {
        return c < 0x20 || (c >= 0x7F && c <= 0x9F);
    }

    private static String quote(String text) {
        StringBuilder out = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (control(c)) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }
}
