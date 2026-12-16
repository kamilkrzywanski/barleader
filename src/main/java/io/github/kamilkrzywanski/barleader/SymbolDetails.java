/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import java.util.List;
import java.util.Objects;

/**
 * What a symbol says about its content beside the content itself.
 *
 * @param identifier           the symbology identifier of ISO/IEC 15424, such as {@code ]C1} for a GS1-128 or
 *                             {@code ]Q3} for a GS1 QR Code, as a hand scanner sends it in front of the text; empty for
 *                             the symbologies that have none. Its modifier is the one without the ECI protocol, as the
 *                             text is decoded and holds no ECI designators
 * @param ecis                 the Extended Channel Interpretations the symbol announces, in their order, such as 26 for
 *                             UTF-8; empty when it announces none. The text is decoded by them already
 * @param sequence             the place of the symbol in a message split over several, or null when it stands alone
 * @param readerInitialisation whether the symbol is meant to set up the reader, not to be read as data
 */
public record SymbolDetails(String identifier, List<Integer> ecis, Sequence sequence, boolean readerInitialisation) {
    /** The details of a symbol that says nothing about itself. */
    public static final SymbolDetails NONE = new SymbolDetails("", List.of(), null, false);

    /**
     * The place of a symbol in a message split over several: structured append of QR Code, Data Matrix and Aztec Code,
     * or a Macro PDF417. The texts of the symbols with one {@code id}, put together by {@code index}, are the message.
     *
     * @param index from 0
     * @param size  how many symbols there are, or 0 when the symbol does not tell
     * @param id    what the symbols of one message share, possibly empty
     */
    public record Sequence(int index, int size, String id) {
        public Sequence {
            id = Objects.requireNonNull(id, "id");
            if (index < 0 || size < 0) {
                throw new IllegalArgumentException("index and size must not be negative");
            }
        }
    }

    public SymbolDetails {
        identifier = Objects.requireNonNull(identifier, "identifier");
        ecis = List.copyOf(ecis);
    }

    /** The details of a symbol that only has an identifier. */
    public static SymbolDetails of(String identifier) {
        return new SymbolDetails(identifier, List.of(), null, false);
    }

    /**
     * Whether the content is GS1 element strings, each an application identifier with its value: GS1-128, GS1 DataBar,
     * GS1 DataMatrix, GS1 QR Code and GS1 Aztec Code. A value of variable length that is not the last ends with
     * {@code \u001D} in the text.
     */
    public boolean gs1() {
        return switch (identifier) {
            case "]C1", "]e0", "]d2", "]d8", "]Q3", "]z1", "]z7" -> true;
            default -> false;
        };
    }
}
