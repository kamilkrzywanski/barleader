package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.MatrixEvidence.Guard;
import io.github.kamilkrzywanski.barleader.MatrixEvidence.Ring;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MatrixEvidenceTest {
    @Test
    void snapshotOwnsItsCoordinatesAndLists() {
        double[] point = {10, 20, 3, 1};
        List<Ring> rings = new ArrayList<>(List.of(new Ring(point)));
        List<Guard> guards = new ArrayList<>(List.of(new Guard(4, 5)));
        MatrixEvidence evidence = new MatrixEvidence(true, true, true, rings, rings, guards);

        point[0] = 100;
        rings.clear();
        guards.clear();

        assertEquals(List.of(new Ring(10, 20, 3)), evidence.qrRings());
        assertEquals(evidence.qrRings(), evidence.aztecRings());
        assertEquals(List.of(new Guard(4, 5)), evidence.pdf417Guards());
        assertThrows(UnsupportedOperationException.class, () -> evidence.qrRings().clear());
        assertThrows(UnsupportedOperationException.class, () -> evidence.aztecRings().clear());
        assertThrows(UnsupportedOperationException.class, () -> evidence.pdf417Guards().clear());
    }
}
