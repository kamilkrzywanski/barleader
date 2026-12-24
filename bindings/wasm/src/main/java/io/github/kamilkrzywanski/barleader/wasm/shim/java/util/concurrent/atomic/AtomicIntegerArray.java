// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.wasm.shim.java.util.concurrent.atomic;

/** An array read and written by one thread. */
public class AtomicIntegerArray {
    private final int[] values;

    public AtomicIntegerArray(int length) {
        values = new int[length];
    }

    public final int length() {
        return values.length;
    }

    public final int get(int index) {
        return values[index];
    }

    public final void set(int index, int value) {
        values[index] = value;
    }
}
