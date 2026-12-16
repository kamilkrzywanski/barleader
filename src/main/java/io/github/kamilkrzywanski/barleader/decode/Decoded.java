/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.decode;

import io.github.kamilkrzywanski.barleader.SymbolDetails;

/**
 * A decoded payload: its text and the bytes the symbol stores, before any character set is
 * applied and without ECI designators, as zxing-cpp's {@code Content::bytes}, and what the symbol says about
 * them, or null when its decoder tells no more than the symbology does.
 */
public record Decoded(String text, byte[] bytes, SymbolDetails details) {
    public Decoded(String text, byte[] bytes) {
        this(text, bytes, null);
    }
}
