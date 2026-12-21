/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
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

    @Test
    void stopIsCheckedBeforeSubmittingWorkEvenWithAnInlineExecutor() {
        AtomicInteger calls = new AtomicInteger();
        List<Integer> taken = new ArrayList<>();
        Fanout fanout = Fanout.on(Runnable::run);
        List<Callable<Integer>> jobs = List.of(calls::incrementAndGet, calls::incrementAndGet);
        fanout.inOrder(jobs, () -> true, taken::add);
        assertEquals(0, calls.get());
        fanout.inOrder(jobs, () -> calls.get() > 0, taken::add);
        assertEquals(1, calls.get());
        assertTrue(taken.isEmpty());
    }

    @Test
    @Timeout(10)
    void waitingForAPermitDoesNotCommitAJobToRunningAfterStop() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        List<Thread> workers = new ArrayList<>();
        Executor executor = task -> {
            Thread worker = new Thread(task);
            workers.add(worker);
            worker.start();
            // The first result is ready, the second job holds the permit and the third waits for it.
            awaitState(worker, workers.size() == 1 ? Thread.State.TERMINATED : Thread.State.WAITING);
        };
        List<Integer> taken = new ArrayList<>();
        try {
            Fanout.on(executor).limited(1).<Integer>inOrder(List.of(() -> 1, () -> {
                release.await();
                return 2;
            }, calls::incrementAndGet), () -> !taken.isEmpty(), taken::add);
            assertEquals(List.of(1), taken);
        } finally {
            release.countDown();
            for (Thread worker : workers) {
                worker.join();
            }
        }
        assertEquals(0, calls.get());
    }

    private static void awaitState(Thread worker, Thread.State expected) {
        while (worker.getState() != expected) {
            if (Thread.currentThread().isInterrupted() || (expected != Thread.State.TERMINATED && !worker.isAlive())) {
                throw new AssertionError("Unexpected worker state " + worker.getState());
            }
            Thread.yield();
        }
    }

    @Test
    @Timeout(10)
    void interruptedRunAllWaitsForWritesAndRestoresTheFlag() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();
        AtomicInteger observed = new AtomicInteger();
        Thread caller = new Thread(() -> {
            Executor executor = task -> {
                Thread worker = new Thread(task);
                worker.start();
                awaitState(worker, Thread.State.WAITING);
            };
            Runnable write = () -> {
                try {
                    release.await();
                } catch (InterruptedException exception) {
                    throw new AssertionError(exception);
                }
                writes.incrementAndGet();
            };
            Fanout.on(executor).runAll(List.of(write, write));
            if (Thread.currentThread().isInterrupted()) {
                observed.set(writes.get());
            }
        });
        try {
            caller.start();
            awaitState(caller, Thread.State.WAITING);
            caller.interrupt();
            while (caller.isInterrupted() && caller.isAlive()) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException();
                }
                Thread.yield();
            }
            awaitState(caller, Thread.State.WAITING);
        } finally {
            release.countDown();
            caller.join();
        }
        assertEquals(2, observed.get());
    }

    @Test
    @Timeout(10)
    void runAllJoinsRemainingWritersBeforePropagatingTheFirstFailure() throws InterruptedException {
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Throwable> observed = new AtomicReference<>();
        IllegalStateException first = new IllegalStateException("first");
        Thread caller = new Thread(() -> {
            AtomicInteger submitted = new AtomicInteger();
            Fanout fanout = Fanout.on(task -> {
                if (submitted.getAndIncrement() == 0) {
                    task.run();
                } else {
                    Thread worker = new Thread(task);
                    worker.start();
                    awaitState(worker, Thread.State.WAITING);
                }
            });
            try {
                fanout.runAll(List.of(() -> { throw first; }, () -> {
                    try {
                        release.await();
                    } catch (InterruptedException exception) {
                        throw new AssertionError(exception);
                    }
                    throw new AssertionError("second");
                }));
            } catch (RuntimeException | Error failure) {
                observed.set(failure);
            }
        });
        try {
            caller.start();
            // The first task has failed, but the second still owns the buffer.
            awaitState(caller, Thread.State.WAITING);
        } finally {
            release.countDown();
            caller.join();
        }
        assertSame(first, observed.get());
    }
}
