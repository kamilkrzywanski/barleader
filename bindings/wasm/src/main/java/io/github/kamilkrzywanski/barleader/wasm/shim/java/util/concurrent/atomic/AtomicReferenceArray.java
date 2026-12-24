// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.wasm.shim.java.util.concurrent.atomic;

/** An array read and written by one thread. */
public class AtomicReferenceArray<E> {
    private final Object[] values;

    public AtomicReferenceArray(int length) {
        values = new Object[length];
    }

    public final int length() {
        return values.length;
    }

    @SuppressWarnings("unchecked")
    public final E get(int index) {
        return (E) values[index];
    }

    public final void set(int index, E value) {
        values[index] = value;
    }

    public final E getAndSet(int index, E value) {
        E before = get(index);
        values[index] = value;
        return before;
    }

    public final boolean compareAndSet(int index, E expected, E value) {
        if (values[index] != expected) {
            return false;
        }
        values[index] = value;
        return true;
    }
}
