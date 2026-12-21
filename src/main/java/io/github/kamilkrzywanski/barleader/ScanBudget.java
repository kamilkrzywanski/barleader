/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import io.github.kamilkrzywanski.barleader.decode.HitCollector;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** One scan's deadline and attempt count. Parallel jobs log reads, the caller charges them in order. */
final class ScanBudget {
    private final ReadOptions options;
    private final long startNanos;
    /** {@code Long.MAX_VALUE} when the read has no time budget. */
    private final long budgetNanos;
    private int attempts;
    /**
     * Attempts that fast mode's steps after the variants took in aggressive mode, which the
     * aggressive steps after them get on top of their own budget.
     */
    private int lent;
    /** The attempts of the step this thread runs as a job of aggressive mode's own steps, or null. */
    private final ThreadLocal<StepLog> logged = new ThreadLocal<>();
    /**
     * Set once those steps are taken no further: a step still running then makes no more attempts.
     * Only the calling thread writes it, as it checks and replays the steps in order; the jobs read it.
     */
    private volatile boolean tailStopped;
    /** How many attempts each of those steps logged once it finished, -1 before; and how many were left when they started. */
    private AtomicIntegerArray tailCounts;
    private int tailBudget;
    private int loggedSteps;

    ScanBudget(ReadOptions options) {
        this.options = options;
        this.startNanos = System.nanoTime();
        long millis = options.timeBudgetMillis();
        this.budgetNanos = millis >= Long.MAX_VALUE / 1_000_000L ? Long.MAX_VALUE : millis * 1_000_000L;
    }

    int attempts() {
        return attempts;
    }

    void count() {
        attempts++;
    }

    void lendSince(int before) {
        lent += attempts - before;
    }

    void charge(ScanBudget preview) {
        attempts += preview.attempts - preview.lent;
    }

    long remainingMillis() {
        if (budgetNanos == Long.MAX_VALUE) {
            return Long.MAX_VALUE;
        }
        return Math.max(1, (budgetNanos - (System.nanoTime() - startNanos)) / 1_000_000L);
    }

    void beginTail() {
        loggedSteps = 0;
        tailStopped = false;
    }

    void stopTail() {
        tailStopped = true;
    }

    List<Logged> log() {
        StepLog log = logged.get();
        return log == null ? null : log.entries;
    }

    void runTail(List<Callable<List<Logged>>> steps, Fanout fanout, BooleanSupplier stop, Consumer<List<Logged>> replay) {
        tailCounts = new AtomicIntegerArray(steps.size());
        for (int i = 0; i < steps.size(); i++) {
            tailCounts.set(i, -1);
        }
        tailBudget = options.maxAttempts() + lent - attempts;
        try {
            fanout.inOrder(steps, () -> {
                boolean stopped = stop.getAsBoolean();
                tailStopped |= stopped;
                return stopped;
            }, replay);
        } finally {
            stopTail();
        }
    }

    /** {@code step} as a job that logs its attempts on its own thread; the jobs are numbered in the order they are made. */
    Callable<List<Logged>> logging(Runnable step) {
        int index = loggedSteps++;
        return () -> {
            StepLog log = new StepLog(index);
            logged.set(log);
            try {
                step.run();
            } finally {
                logged.remove();
            }
            tailCounts.set(index, log.entries.size());
            return log.entries;
        };
    }

    /**
     * Whether no further attempt of {@code log}'s step can count: the attempts the steps before it
     * that finished logged, and its own, already use up the attempts left. A step before it still
     * running only adds to them.
     */
    private boolean beyondBudget(StepLog log) {
        int before = 0;
        for (int i = 0; i < log.step; i++) {
            before += Math.max(0, tailCounts.get(i));
        }
        return before + log.entries.size() >= tailBudget;
    }

    /** The attempts one step of the parallel tail logged. */
    private static final class StepLog {
        final int step;
        final List<Logged> entries = new ArrayList<>();

        StepLog(int step) {
            this.step = step;
        }
    }

    /**
     * One attempt a logged step made: what {@code tryGray} read, what {@code tryBand} read, or a
     * hit the localizer decoded or the correlator found, null when it found none.
     */
    record Logged(int kind, List<BarcodeHit> read, BarcodeHit hit) {
        static final int READ = 0;
        static final int BAND = 1;
        static final int HIT = 2;
    }

    boolean stop(HitCollector hits) {
        // A step running as a job logs every attempt; the calling thread replays them and stops there.
        StepLog log = logged.get();
        if (log != null) {
            return tailStopped || outOfTime() || beyondBudget(log);
        }
        if (!options.findAll() && !hits.isEmpty()) {
            return true;
        }
        return attempts >= options.maxAttempts() + lent || outOfTime();
    }

    boolean outOfTime() {
        if (Thread.currentThread().isInterrupted()) {
            return true;
        }
        return budgetNanos != Long.MAX_VALUE && System.nanoTime() - startNanos >= budgetNanos;
    }
}
