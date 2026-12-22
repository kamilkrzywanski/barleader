package io.github.kamilkrzywanski.barleader.eval;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotReportTest {
    @Test
    void selectsWholeFoldersOnceInSnapshotOrder() {
        var first = new Snapshot.Source(Path.of("a"), "external/zxing-blackbox/ean13-5/01.png");
        var second = new Snapshot.Source(Path.of("b"), "external/zxing-blackbox/upca-6/01.png");
        var extra = new Snapshot.Source(Path.of("c"), "external/zxing-blackbox/upca-60/01.png");
        var all = List.of(first, second, extra);
        String root = "external/zxing-blackbox/";
        assertEquals(all, Snapshot.select(all, List.of()));
        assertEquals(List.of(first, second), Snapshot.select(all,
                List.of(root + "upca-6", root + "ean13-5/", root + "upca-6")));
        assertThrows(IllegalArgumentException.class, () -> Snapshot.select(all, List.of(root, "missing")));
    }

    @Test
    void comparesMatchesOnTheSameImageAndSkipsUnpairedReads() {
        var hit = new Labels.Read("EAN_13", "4000492512476", "scan-line", 0, 1, List.of());
        var fit = new Labels.Read("EAN_13", hit.text(), "ean-fit", 0, 1, List.of());
        var wrong = new Labels.Read("UPC_E", "10004924", "original", 0, 1, List.of());
        var error = new Labels.Read(Snapshot.ERROR, "failed", "", 0, 0, List.of());
        String name = "external/kaist-deal/barcode_bb/single_test/4000492512476.jpg";
        var source = new Snapshot.Source(Path.of(name), name);
        String report = SnapshotReport.render(List.of(
                new Snapshot.Outcome(source, Map.of("fast", List.of(hit), "aggr", List.of(fit)), false),
                new Snapshot.Outcome(source, Map.of("fast", List.of(wrong), "aggr", List.of(fit)), false),
                new Snapshot.Outcome(source, Map.of("fast", List.of(hit), "aggr", List.of()), false),
                new Snapshot.Outcome(source, Map.of("fast", List.of(error), "aggr", List.of(fit)), false),
                new Snapshot.Outcome(source, Map.of("fast", List.of(hit)), false)));
        assertTrue(report.contains("| scan-line | 2 | 0 | 1 | 0 |"));
        assertTrue(report.contains("| ean-fit | 0 | 2 | 0 | 1 |"));
    }
}
