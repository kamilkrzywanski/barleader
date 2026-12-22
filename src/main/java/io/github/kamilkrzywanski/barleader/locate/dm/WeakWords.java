/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.locate.dm;

import io.github.kamilkrzywanski.barleader.ecc.ReedSolomon;
import io.github.kamilkrzywanski.barleader.ecc.ReedSolomonException;

import java.util.Arrays;

/** Bit outside every QR and Aztec word, carried through deinterleaving with its value. */
final class WeakWords {
    static final int MARK = 1 << 16;

    private WeakWords() {
    }

    /** Preserve ordinary correction on each block. Only retry failures, leaving two check symbols spare. */
    static boolean correct(ReedSolomon.Field field, int[] words, int checks) {
        int[] positions = null;
        int count = 0;
        for (int i = 0; i < words.length; i++) {
            if ((words[i] & MARK) != 0) {
                words[i] ^= MARK;
                if (positions == null) {
                    positions = new int[words.length];
                }
                positions[count++] = i;
            }
        }
        // The block belongs to this decode only. A failed block is discarded
        // unless we need the original values for a second correction.
        if (count < 3 || count > checks * 2 / 3) {
            return ReedSolomon.decode(field, words, checks, null) >= 0;
        }
        try {
            ReedSolomon.correct(field, words, checks);
            return true;
        } catch (ReedSolomonException failed) {
            int used = ReedSolomon.decode(field, words, checks, Arrays.copyOf(positions, count));
            return used >= 0 && used <= checks - 2;
        }
    }
}
