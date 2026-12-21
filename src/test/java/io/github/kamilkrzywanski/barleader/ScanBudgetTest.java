package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.decode.HitCollector;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScanBudgetTest {
    @Test
    void previewChargesOnlyAttemptsThatCountAgainstTheLimit() {
        ReadOptions options = ReadOptions.aggressive().maxAttempts(2).timeBudgetMillis(Long.MAX_VALUE);
        ScanBudget preview = new ScanBudget(options);
        preview.count();
        int beforeCandidates = preview.attempts();
        preview.count();
        preview.lendSince(beforeCandidates);

        ScanBudget full = new ScanBudget(options);
        full.charge(preview);
        HitCollector hits = new HitCollector();
        assertEquals(Long.MAX_VALUE, full.remainingMillis());
        assertFalse(full.stop(hits));
        full.count();
        assertTrue(full.stop(hits));
    }
}
