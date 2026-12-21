/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Runs the independent pieces of one read. With an executor, every piece is handed to it and the
 * calling thread then runs, in order, each piece the executor has not started yet. A saturated
 * executor, or one whose own thread is the caller, therefore cannot deadlock a read. Without an
 * executor everything runs on the calling thread, and {@link #inOrder} does not start a piece
 * once {@code stop} is true.
 */
final class Fanout {
    private static final Fanout SEQUENTIAL = new Fanout(null);

    private final Executor executor;
    /** The most pieces of one {@link #inOrder} call that run at once, or 0 for as many as there are threads. */
    private final int running;

    private Fanout(Executor executor) {
        this(executor, 0);
    }

    private Fanout(Executor executor, int running) {
        this.executor = executor;
        this.running = running;
    }

    static Fanout sequential() {
        return SEQUENTIAL;
    }

    static Fanout on(Executor executor) {
        return new Fanout(executor);
    }

    /**
     * The pool behind {@link BarcodeReader#parallel()}: daemon threads, one fewer than the
     * processors and at most three. A read runs on the pool and its calling thread; past four
     * threads it returned the Arte-Lab photos a fifth sooner for two thirds more CPU time.
     */
    static Fanout shared() {
        return SharedPool.FANOUT;
    }

    /**
     * This fanout with at most {@code running} pieces of each {@link #inOrder} call running at once. Each
     * piece of a large frame holds copies of it, and four at once held 80 MB more than two at 20 megapixels.
     */
    Fanout limited(int running) {
        return executor == null || running == this.running ? this : new Fanout(executor, running);
    }

    /** Whether the pieces may run side by side, on an executor. */
    boolean parallel() {
        return executor != null;
    }

    /** Runs every task and returns when all of them have finished. */
    void runAll(List<Runnable> tasks) {
        if (executor == null || tasks.size() < 2) {
            tasks.forEach(Runnable::run);
            return;
        }
        List<FutureTask<Void>> futures = new ArrayList<>(tasks.size());
        for (Runnable task : tasks) {
            futures.add(submit(new FutureTask<>(task, null)));
        }
        // A failed piece does not stop its siblings writing to shared buffers.
        // Join them all before propagating the first failure in submission order.
        Throwable first = null;
        for (FutureTask<Void> future : futures) {
            future.run();
            try {
                await(future, true);
            } catch (RuntimeException | Error failure) {
                if (first == null) {
                    first = failure;
                }
            }
        }
        if (first instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (first instanceof Error error) {
            throw error;
        }
    }

    /**
     * Hands each result to {@code accept} in list order. {@code stop} is checked before each one;
     * once it is true, no further result is accepted, and pieces that have not started do not run.
     */
    <T> void inOrder(List<Callable<T>> jobs, BooleanSupplier stop, Consumer<T> accept) {
        if (executor == null) {
            for (Callable<T> job : jobs) {
                if (stop.getAsBoolean()) {
                    return;
                }
                accept.accept(call(job));
            }
            return;
        }
        List<FutureTask<T>> futures = new ArrayList<>(jobs.size());
        // A piece waits for a permit only while it runs, and the pieces do not wait for each other, so a
        // piece that holds one always finishes; one that calls runAll runs what no thread has started itself.
        Semaphore permits = running > 0 ? new Semaphore(running) : null;
        // A FutureTask can already be running while it waits for a permit. cancel(false)
        // cannot keep its callable from proceeding once the permit becomes available.
        AtomicBoolean stopped = permits == null ? null : new AtomicBoolean();
        try {
            for (Callable<T> job : jobs) {
                // An executor may run a job inline. The budget can expire during submission.
                if (stop.getAsBoolean()) {
                    return;
                }
                futures.add(submit(new FutureTask<>(permits == null ? job : () -> {
                    permits.acquireUninterruptibly();
                    try {
                        return stopped.get() ? null : job.call();
                    } finally {
                        permits.release();
                    }
                })));
            }
            for (FutureTask<T> future : futures) {
                if (stop.getAsBoolean()) {
                    return;
                }
                future.run();
                T result = await(future, false);
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                accept.accept(result);
            }
        } finally {
            if (stopped != null) {
                stopped.set(true);
            }
            for (FutureTask<T> future : futures) {
                future.cancel(false);
            }
        }
    }

    private <T> FutureTask<T> submit(FutureTask<T> task) {
        try {
            executor.execute(task);
        } catch (RejectedExecutionException rejected) {
            // The caller runs it when its turn comes.
        }
        return task;
    }

    static <T> T call(Callable<T> job) {
        try {
            return job.call();
        } catch (RuntimeException | Error exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    /** A runAll worker can still be writing to a shared buffer. Join it even on interruption. */
    private static <T> T await(FutureTask<T> future, boolean join) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    return future.get();
                } catch (InterruptedException exception) {
                    interrupted = true;
                    if (!join) {
                        return null;
                    }
                }
            }
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause() == null ? exception : exception.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException(cause);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static final class SharedPool {
        static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(
                Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() - 1)),
                runnable -> {
                    Thread thread = new Thread(runnable, "barleader");
                    thread.setDaemon(true);
                    return thread;
                });
        static final Fanout FANOUT = new Fanout(EXECUTOR);

        private SharedPool() {
        }
    }
}
