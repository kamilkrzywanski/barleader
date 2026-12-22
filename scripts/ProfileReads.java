/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
import com.sun.management.ThreadMXBean;
import io.github.kamilkrzywanski.barleader.BarcodeHit;
import io.github.kamilkrzywanski.barleader.BarcodeReader;
import io.github.kamilkrzywanski.barleader.ReadOptions;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Run with java -cp target/classes scripts/ProfileReads.java fast <directory>.
 * One sequential read per TSV row. With --jfr, also report samples by stage on stderr.
 * This standalone tool keeps management and JFR dependencies out of the library.
 */
public final class ProfileReads {
    private static final Pattern IMAGE = Pattern.compile("(?i)\\.(jpe?g|png|bmp|gif|webp)$");
    private static final String PACKAGE = BarcodeReader.class.getPackageName() + ".";

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            throw new IllegalArgumentException("Expected quick|fast|aggr|fast-all|aggr-all <image or directory>"
                    + " [--stride n] [--repeat n] [--jfr file]");
        }
        ReadOptions options = switch (args[0]) {
            case "quick" -> ReadOptions.quick();
            case "fast", "fast-all" -> ReadOptions.fast();
            case "aggr", "aggr-all" -> ReadOptions.aggressive();
            default -> throw new IllegalArgumentException("Unknown mode " + args[0]);
        };
        options = options.findAll(args[0].endsWith("-all")).timeBudgetMillis(Long.MAX_VALUE);
        Path root = Path.of(args[1]);
        Path jfr = null;
        int stride = 1;
        int repeats = 1;
        for (int i = 2; i < args.length; i += 2) {
            if (i + 1 == args.length) {
                throw new IllegalArgumentException("Missing value for " + args[i]);
            }
            switch (args[i]) {
                case "--jfr" -> jfr = Path.of(args[i + 1]);
                case "--stride" -> stride = Integer.parseInt(args[i + 1]);
                case "--repeat" -> repeats = Integer.parseInt(args[i + 1]);
                default -> throw new IllegalArgumentException("Unknown option " + args[i]);
            }
        }
        if (stride < 1 || repeats < 1) {
            throw new IllegalArgumentException("Stride and repeat must be positive");
        }
        List<Path> paths;
        try (Stream<Path> files = Files.walk(root)) {
            paths = files.filter(Files::isRegularFile)
                    .filter(p -> IMAGE.matcher(p.getFileName().toString()).find())
                    .sorted().toList();
        }
        if (paths.isEmpty()) {
            throw new IllegalArgumentException("No images in " + root);
        }
        ThreadMXBean bean = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
        if (bean == null || !bean.isCurrentThreadCpuTimeSupported() || !bean.isThreadAllocatedMemorySupported()) {
            throw new UnsupportedOperationException("Run on a JDK with thread CPU and allocation counters");
        }
        bean.setThreadCpuTimeEnabled(true);
        bean.setThreadAllocatedMemoryEnabled(true);
        if (jfr != null) {
            Files.createFile(jfr);
        }
        BarcodeReader reader = BarcodeReader.sequential();
        for (int i = 0; i < 10; i++) {
            reader.read(image(paths.get((int) ((long) i * paths.size() / 10))), options);
        }

        List<Long> elapsed = new ArrayList<>();
        long cpu = 0;
        long bytes = 0;
        int misses = 0;
        System.out.println("run\timage\twall_ns\tcpu_ns\tbytes\thits\tattempts");
        try (Recording recording = jfr == null ? null : new Recording()) {
            if (recording != null) {
                recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(5)).withStackTrace();
                recording.enable("jdk.ObjectAllocationSample").with("throttle", "500/s").withStackTrace();
                recording.start();
            }
            for (int run = 0; run < repeats; run++) {
                for (long i = 0; i < paths.size(); i += stride) {
                    Path path = paths.get((int) i);
                    BufferedImage image = image(path);
                    long startCpu = bean.getCurrentThreadCpuTime();
                    long startBytes = bean.getCurrentThreadAllocatedBytes();
                    long start = System.nanoTime();
                    List<BarcodeHit> hits = reader.read(image, options);
                    long wall = System.nanoTime() - start;
                    long allocated = bean.getCurrentThreadAllocatedBytes() - startBytes;
                    long used = bean.getCurrentThreadCpuTime() - startCpu;
                    elapsed.add(wall);
                    cpu += used;
                    bytes += allocated;
                    if (hits.isEmpty()) {
                        misses++;
                    }
                    String name = root.equals(path) ? path.getFileName().toString() : root.relativize(path).toString();
                    System.out.printf(Locale.ROOT, "%d\t%s\t%d\t%d\t%d\t%d\t%s%n", run + 1, name.replaceAll("[\\t\\r\\n]", " "),
                            wall, used, allocated, hits.size(), String.join(",", hits.stream().map(BarcodeHit::attempt).toList()));
                }
            }
            if (recording != null) {
                recording.stop();
                recording.dump(jfr);
            }
        }
        elapsed.sort(null);
        int n = elapsed.size();
        System.err.printf(Locale.ROOT, "%s: %d reads, %d misses, wall p50 %.2f ms p95 %.2f ms,"
                        + " mean CPU %.2f ms, %.2f MB allocated/read%n",
                args[0], n, misses, elapsed.get((n - 1) / 2) / 1e6, elapsed.get((int) Math.ceil(n * 0.95) - 1) / 1e6,
                cpu / 1e6 / n, bytes / 1e6 / n);
        if (jfr != null) {
            stages(jfr);
        }
    }

    private static BufferedImage image(Path file) throws IOException {
        BufferedImage image = ImageIO.read(file.toFile());
        if (image == null) {
            throw new IOException("No ImageIO reader for " + file);
        }
        return image;
    }

    private static final class Samples {
        long cpu;
        long bytes;
    }

    private static void stages(Path jfr) throws IOException {
        Map<String, Samples> byStage = new TreeMap<>();
        long cpu = 0;
        long bytes = 0;
        try (RecordingFile recording = new RecordingFile(jfr)) {
            while (recording.hasMoreEvents()) {
                RecordedEvent event = recording.readEvent();
                if (event.getStackTrace() == null) {
                    continue;
                }
                String stage = stage(event.getStackTrace().getFrames());
                if (stage == null) {
                    continue;
                }
                Samples samples = byStage.computeIfAbsent(stage, ignored -> new Samples());
                switch (event.getEventType().getName()) {
                    case "jdk.ExecutionSample" -> {
                        samples.cpu++;
                        cpu++;
                    }
                    case "jdk.ObjectAllocationSample" -> {
                        long weight = event.getLong("weight");
                        samples.bytes += weight;
                        bytes += weight;
                    }
                }
            }
        }
        System.err.printf("Stage\tCPU samples (%d)\tCPU %%\tAllocation weight %%%n", cpu);
        for (var entry : byStage.entrySet()) {
            Samples s = entry.getValue();
            System.err.printf(Locale.ROOT, "%s\t%d\t%.2f\t%.2f%n", entry.getKey(), s.cpu,
                    100.0 * s.cpu / Math.max(1, cpu), 100.0 * s.bytes / Math.max(1, bytes));
        }
    }

    /** Charge each sample once, to the innermost known stage. Ignore ImageIO and the harness. */
    private static String stage(List<RecordedFrame> frames) {
        String stage = null;
        for (RecordedFrame frame : frames) {
            var method = frame.getMethod();
            if (method == null) {
                continue;
            }
            String type = method.getType().getName();
            if (!type.startsWith(PACKAGE)) {
                continue;
            }
            if (type.equals(PACKAGE + "BarcodeReader") && method.getName().equals("read")) {
                return stage == null ? "other" : stage;
            }
            if (stage != null) {
                continue;
            }
            String name = type.substring(PACKAGE.length());
            if (name.equals("Scan")) {
                stage = switch (method.getName()) {
                    case "tryOriginals", "retailTurned" -> "original";
                    case "linearRegions", "locate" -> "linear location";
                    case "matrixEvidence" -> "matrix evidence";
                    case "readCandidates", "tryLinearBands", "refineMissedBands" -> "linear candidates";
                    case "runAttempts", "tryGray", "tryBinary" -> "variants";
                    case "tryTiles", "readTextureBoxes", "readSmallPatches" -> "tiles";
                    case "tryDownscale" -> "downscale";
                    case "tryColourChannels" -> "colour";
                    case "tryEanHalves" -> "EAN halves";
                    case "runTraces" -> "traces";
                    case "deblurred", "tryDeblurredBands" -> "deblur";
                    case "tryPdf417Fit" -> "matrix fits";
                    default -> null;
                };
            } else if (name.equals("MatrixReader")) {
                stage = method.getName().endsWith("Fit") || method.getName().equals("outlines") || method.getName().equals("fitPatch")
                        ? "matrix fits" : "traces";
            } else if (name.equals("MatrixEvidence")) {
                stage = "matrix evidence";
            } else if (name.equals("LineReader") || name.equals("BandReader")) {
                stage = "linear candidates";
            } else if (name.equals("image.GrayImages") && method.getName().equals("convert")) {
                stage = "input conversion";
            } else if (name.startsWith("decode.") && name.endsWith("Fit")) {
                stage = name.substring("decode.".length());
            }
        }
        return null;
    }
}
