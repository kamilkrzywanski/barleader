/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import java.util.function.Supplier;

/** A value built once, by the first job that asks for it; a job that asks meanwhile waits for it. */
final class Once<T> {
    private Supplier<T> make;
    private T value;

    Once(Supplier<T> make) {
        this.make = make;
    }

    synchronized T get() {
        if (make != null) {
            value = make.get();
            make = null;
        }
        return value;
    }

    /** The value if a job built it, or null. */
    synchronized T made() {
        return value;
    }
}
