/*
 * Copyright 2021 ZXing authors
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.encode;

import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.ArrayList;
import java.util.List;

/**
 * The character sets a text needs, in the order the minimal encoder tries them: ISO-8859-1 first,
 * then the first of a fixed list that encodes each character ISO-8859-1 cannot, and UTF-8 and
 * UTF-16BE when some character needs them.
 *
 * <p>Ported from ZXing 3.5.4 {@code com.google.zxing.common.ECIEncoderSet} (Apache License 2.0, the
 * ZXing authors).
 */
public final class EciEncoderSet {
    private static final List<Charset> CHARSETS = new ArrayList<>();

    static {
        String[] names = {"IBM437", "ISO-8859-2", "ISO-8859-3", "ISO-8859-4", "ISO-8859-5", "ISO-8859-6", "ISO-8859-7",
                "ISO-8859-8", "ISO-8859-9", "ISO-8859-10", "ISO-8859-11", "ISO-8859-13", "ISO-8859-14", "ISO-8859-15",
                "ISO-8859-16", "windows-1250", "windows-1251", "windows-1252", "windows-1256", "Shift_JIS"};
        for (String name : names) {
            // As in ZXing, only a set its ECI table knows by this name: IBM437 is not.
            if (Eci.value(name) >= 0) {
                try {
                    CHARSETS.add(Charset.forName(name));
                } catch (UnsupportedCharsetException absent) {
                    // not on this JDK
                }
            }
        }
    }

    private final CharsetEncoder[] encoders;
    private final int priorityEncoderIndex;

    /**
     * @param priorityCharset the set to use for every character it can encode, or null
     * @param fnc1            the character that stands for FNC1 in GS1 text, or -1
     */
    public EciEncoderSet(String stringToEncode, Charset priorityCharset, int fnc1) {
        List<CharsetEncoder> neededEncoders = new ArrayList<>();
        neededEncoders.add(StandardCharsets.ISO_8859_1.newEncoder());
        CharsetEncoder[] candidates = new CharsetEncoder[CHARSETS.size()];
        boolean needUnicodeEncoder = priorityCharset != null && priorityCharset.name().startsWith("UTF");
        for (int i = 0; i < stringToEncode.length(); i++) {
            int codePoint = stringToEncode.codePointAt(i);
            if (Character.isSupplementaryCodePoint(codePoint)) {
                needUnicodeEncoder = true;
                i++;
                continue;
            }
            char c = (char) codePoint;
            // Character.isSurrogate is public only from Android API 19.
            if (c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE) {
                throw new IllegalArgumentException("Unpaired surrogate at index " + i);
            }
            boolean canEncode = false;
            for (CharsetEncoder encoder : neededEncoders) {
                if (c == fnc1 || encoder.canEncode(c)) {
                    canEncode = true;
                    break;
                }
            }
            if (!canEncode) {
                // CharsetEncoder holds mutable state. Reuse it only within this encoding.
                for (int j = 0; j < candidates.length; j++) {
                    if (candidates[j] == null) {
                        candidates[j] = CHARSETS.get(j).newEncoder();
                    }
                    if (candidates[j].canEncode(c)) {
                        neededEncoders.add(candidates[j]);
                        canEncode = true;
                        break;
                    }
                }
            }
            if (!canEncode) {
                needUnicodeEncoder = true;
            }
        }
        if (neededEncoders.size() == 1 && !needUnicodeEncoder) {
            encoders = new CharsetEncoder[]{neededEncoders.get(0)};
        } else {
            encoders = new CharsetEncoder[neededEncoders.size() + 2];
            int index = 0;
            for (CharsetEncoder encoder : neededEncoders) {
                encoders[index++] = encoder;
            }
            encoders[index] = StandardCharsets.UTF_8.newEncoder();
            encoders[index + 1] = StandardCharsets.UTF_16BE.newEncoder();
        }
        int priority = -1;
        if (priorityCharset != null) {
            for (int i = 0; i < encoders.length; i++) {
                if (encoders[i] != null && priorityCharset.name().equals(encoders[i].charset().name())) {
                    priority = i;
                    break;
                }
            }
        }
        priorityEncoderIndex = priority;
    }

    public int length() {
        return encoders.length;
    }

    public Charset getCharset(int index) {
        return encoders[index].charset();
    }

    public int getEciValue(int encoderIndex) {
        return Eci.value(encoders[encoderIndex].charset().name());
    }

    /** -1 when no priority set was given, or it is not among these. */
    public int getPriorityEncoderIndex() {
        return priorityEncoderIndex;
    }

    public boolean canEncode(int codePoint, int encoderIndex) {
        return encoders[encoderIndex].canEncode(new String(Character.toChars(codePoint)));
    }

    public byte[] encode(int codePoint, int encoderIndex) {
        return new String(Character.toChars(codePoint)).getBytes(encoders[encoderIndex].charset());
    }

    public byte[] encode(String s, int encoderIndex) {
        return s.getBytes(encoders[encoderIndex].charset());
    }
}
