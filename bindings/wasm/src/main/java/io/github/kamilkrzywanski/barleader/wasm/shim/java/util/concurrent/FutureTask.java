// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.wasm.shim.java.util.concurrent;

import java.util.concurrent.Callable;

/** Named by the parallel reads, which need an executor. The browser build never creates one. */
public class FutureTask<V> implements Runnable {
    public FutureTask(Callable<V> callable) {
        throw new UnsupportedOperationException();
    }

    public FutureTask(Runnable runnable, V result) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void run() {
        throw new UnsupportedOperationException();
    }

    public V get() {
        throw new UnsupportedOperationException();
    }

    public boolean cancel(boolean interrupt) {
        throw new UnsupportedOperationException();
    }
}
