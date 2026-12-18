/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A fanout limited to a number of pieces runs no more of one call at once, takes the results in list order
 * as an unlimited one does, and finishes when its pieces fan out again, as a variant whose detectors run
 * side by side does.
 */
class FanoutTest {
    @Test
    void aLimitedFanoutRunsAtMostItsLimitAtOnceAndKeepsTheOrder() {
        ExecutorService executor = Executors.newFixedThreadPool(4);
        try {
            Fanout fanout = Fanout.on(executor).limited(2);
            AtomicInteger running = new AtomicInteger();
            AtomicInteger most = new AtomicInteger();
            List<Callable<Integer>> jobs = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                int index = i;
                jobs.add(() -> {
                    most.accumulateAndGet(running.incrementAndGet(), Math::max);
                    Thread.sleep(20);
                    // A piece that fans out again, as the detectors of a variant do.
                    fanout.runAll(List.of(() -> { }, () -> { }));
                    running.decrementAndGet();
                    return index;
                });
            }
            List<Integer> taken = new ArrayList<>();
            fanout.inOrder(jobs, () -> false, taken::add);
            assertEquals(List.of(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11), taken);
            assertTrue(most.get() <= 2, most.get() + " pieces ran at once");
            assertTrue(most.get() == 2, "the two permits were never used together");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void aSequentialFanoutStaysSequential() {
        Fanout fanout = Fanout.sequential();
        assertTrue(fanout.limited(2) == fanout);
        assertTrue(!fanout.limited(2).parallel());
    }
}
