// SPDX-License-Identifier: Apache-2.0

import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.QrCode;
import io.github.kamilkrzywanski.barleader.QrErrorCorrection;
import io.github.kamilkrzywanski.barleader.QrOptions;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import io.github.kamilkrzywanski.barleader.Symbology;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Writes images and what the reader finds in them on this JVM, for parity.mjs to repeat:
 * {@code java -cp target/classes tests/Corpus.java target/corpus}, in bindings/wasm.
 */
public class Corpus {
    private static final Path SAMPLES = Path.of("../../src/test/resources");
    private static final BarcodeReader READER = new BarcodeReader();
    private static Path out;
    private static final List<String> cases = new ArrayList<>();

    public static void main(String[] args) throws IOException {
        out = Files.createDirectories(Path.of(args[0]));
        samples("official", 2);
        samples("official-rows", 5);
        charsets();
        replay();
        Files.writeString(out.resolve("cases.json"), "[\n" + String.join(",\n", cases) + "\n]\n");
        System.out.println(cases.size() + " cases");
    }

    /** A shared decoder bug can agree across builds. Check the printed labels first. */
    private static void replay() throws IOException {
        Path dir = SAMPLES.resolve("replay");
        for (String line : Files.readAllLines(dir.resolve("manifest.tsv"))) {
            String[] fields = line.split("\t");
            BufferedImage image = ImageIO.read(dir.resolve(fields[0]).toFile());
            List<BarcodeHit> hits = add("replay/" + fields[0], image, false, "fast", true, false);
            boolean matches = fields[1].equals("-") ? hits.isEmpty() : hits.size() == 1
                    && hits.get(0).symbology().name().equals(fields[1])
                    && hits.get(0).text().equals(fields[2])
                    && Arrays.equals(hits.get(0).bytes(), fields[2].getBytes(StandardCharsets.US_ASCII));
            if (!matches) {
                throw new AssertionError("Expected " + line + ", got " + hits);
            }
        }
    }

    /** Every nth sample image, in turn as luminance and in colour, with options that vary. */
    private static void samples(String folder, int step) throws IOException {
        List<String> names = Files.readAllLines(SAMPLES.resolve(folder).resolve("manifest.txt"));
        for (int i = 0, n = 0; i < names.size(); i += step) {
            Path file = SAMPLES.resolve(folder).resolve(names.get(i));
            BufferedImage image = Files.isRegularFile(file) ? ImageIO.read(file.toFile()) : null;
            if (image == null || (long) image.getWidth() * image.getHeight() > 1_500_000) {
                continue;
            }
            String mode = n % 5 == 4 ? "aggressive" : n % 5 == 3 ? "quick" : "fast";
            boolean every = folder.endsWith("rows") || n % 3 == 0;
            add(folder + "/" + names.get(i), image, n % 2 == 1, mode, n % 4 == 2, every);
            n++;
        }
    }

    /** Every character of every ECI character set that Java can write in it. */
    private static void charsets() throws IOException {
        for (String name : new String[] {"IBM437", "ISO-8859-2", "ISO-8859-3", "ISO-8859-4", "ISO-8859-5", "ISO-8859-6",
                "ISO-8859-7", "ISO-8859-8", "ISO-8859-9", "ISO-8859-11", "ISO-8859-13", "ISO-8859-15", "ISO-8859-16",
                "windows-1250", "windows-1251", "windows-1252", "windows-1256", "Shift_JIS", "Big5", "GB2312", "GBK",
                "GB18030", "EUC-KR", "UTF-16BE", "UTF-8"}) {
            Charset charset = Charset.forName(name);
            boolean unicode = name.startsWith("UTF") || name.equals("GB18030");
            var encoder = charset.newEncoder();
            var decoder = charset.newDecoder();
            StringBuilder text = new StringBuilder();
            int part = 0;
            // The sets that hold all of Unicode are sampled, the others are complete.
            for (int c = 0xA0; c < 0x10000; c += unicode ? 23 : 1) {
                if (Character.isSurrogate((char) c) || !encoder.canEncode((char) c)) {
                    continue;
                }
                text.append((char) c);
                if (text.length() == 700) {
                    charset(name, part++, charset, text);
                }
            }
            if (unicode) {
                text.append("\uD83D\uDE00\uD840\uDC87");
            }
            charset(name, part, charset, text);
        }
    }

    private static void charset(String name, int part, Charset charset, StringBuilder text) throws IOException {
        if (text.isEmpty()) {
            return;
        }
        QrOptions options = QrOptions.defaults().charset(charset).errorCorrection(QrErrorCorrection.L);
        BufferedImage image;
        try {
            image = QrCode.encode(text.toString(), options).toImage(3, 4);
        } catch (IllegalArgumentException unwritable) {
            throw new IllegalStateException(name, unwritable);
        }
        add(name + "/" + part, image, false, "fast", false, false);
        text.setLength(0);
    }

    private static List<BarcodeHit> add(String name, BufferedImage source, boolean colour, String mode,
                                        boolean all, boolean every)
            throws IOException {
        int width = source.getWidth();
        int height = source.getHeight();
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, width, height);
        graphics.drawImage(source, 0, 0, null);
        graphics.dispose();
        int[] argb = image.getRGB(0, 0, width, height, null, 0, width);
        byte[] bytes = new byte[colour ? 4 * argb.length : argb.length];
        for (int i = 0; i < argb.length; i++) {
            int r = argb[i] >> 16 & 0xFF;
            int g = argb[i] >> 8 & 0xFF;
            int b = argb[i] & 0xFF;
            if (colour) {
                bytes[4 * i] = (byte) r;
                bytes[4 * i + 1] = (byte) g;
                bytes[4 * i + 2] = (byte) b;
                bytes[4 * i + 3] = (byte) 255;
            } else {
                bytes[i] = (byte) ((77 * r + 150 * g + 29 * b + 128) >> 8);
            }
        }
        ReadOptions options = switch (mode) {
            case "quick" -> ReadOptions.quick();
            case "aggressive" -> ReadOptions.aggressive();
            default -> ReadOptions.fast();
        };
        // Far above what any case takes, so a slow machine reads the same.
        options = options.findAll(all).timeBudgetMillis(Integer.MAX_VALUE);
        if (every) {
            options = options.symbologies(EnumSet.allOf(Symbology.class));
        }
        List<BarcodeHit> hits = colour ? READER.read(image, options) : READER.read(bytes, width, height, options);
        if (name.startsWith("replay/") && !hits.equals(BarcodeReader.parallel().read(bytes, width, height, options))) {
            throw new AssertionError("Parallel reader disagreed on " + name);
        }
        Files.write(out.resolve(cases.size() + ".bin"), bytes);
        cases.add("{\"name\":" + json(name) + ",\"colour\":" + colour + ",\"width\":" + width + ",\"height\":" + height
                + ",\"mode\":\"" + mode + "\",\"findAll\":" + all
                + ",\"formats\":" + (every ? EnumSet.allOf(Symbology.class).stream().map(s -> json(s.name()))
                .collect(Collectors.joining(",", "[", "]")) : "null")
                + ",\"hits\":" + hits.stream().map(Corpus::json).collect(Collectors.joining(",", "[", "]")) + "}");
        return hits;
    }

    private static String json(BarcodeHit hit) {
        var raw = new StringBuilder();
        for (byte b : hit.bytes()) {
            raw.append(raw.isEmpty() ? "" : ",").append(b & 0xFF);
        }
        String corners = hit.corners().stream().map(p -> "[" + p.x() + "," + p.y() + "]").collect(Collectors.joining(",", "[", "]"));
        return "{\"format\":\"" + hit.symbology() + "\",\"text\":" + json(hit.text()) + ",\"raw\":[" + raw
                + "],\"orientation\":" + hit.orientationDegrees() + ",\"confidence\":" + hit.confidence()
                + ",\"corners\":" + corners + "}";
    }

    private static String json(String text) {
        var quoted = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            quoted.append(c >= ' ' && c < 127 && c != '"' && c != '\\' ? String.valueOf(c) : String.format("\\u%04x", (int) c));
        }
        return quoted.append('"').toString();
    }
}
