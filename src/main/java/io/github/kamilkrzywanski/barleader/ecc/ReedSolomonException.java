/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.ecc;

/**
 * A Reed-Solomon codeword that cannot be corrected. Readers try many candidates and most fail, so
 * the exception carries no stack trace, as zxing-cpp's decoder returns a value instead of throwing.
 * It leaves the trace out in {@link #fillInStackTrace()}: Android has the constructor of
 * {@code Exception} that does it from API 24 only (see docs/ANDROID.md).
 */
public final class ReedSolomonException extends Exception {
    public ReedSolomonException(String message) {
        super(message);
    }

    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }
}
