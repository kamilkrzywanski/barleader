// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.wasm.shim.java.util.concurrent;

/** Named by the parallel reads, which need an executor. The browser build never creates one. */
public class Semaphore {
    public Semaphore(int permits) {
        throw new UnsupportedOperationException();
    }

    public void acquireUninterruptibly() {
        throw new UnsupportedOperationException();
    }

    public void release() {
        throw new UnsupportedOperationException();
    }
}
