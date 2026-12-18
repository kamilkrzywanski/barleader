/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * One decoded barcode.
 *
 * @param text                decoded payload
 * @param symbology           symbology that produced {@code text}
 * @param corners             polygon in the source image, possibly empty when the decoder
 *                            did not return points
 * @param orientationDegrees  clockwise degrees with Y pointing down, or {@code -1} when unknown
 * @param confidence          heuristic in {@code [0, 1]}, higher for cheaper successful attempts
 * @param attempt             diagnostic name of the attempt that produced this hit
 * @param bytes               the content as the symbol stores it, before any character set is
 *                            applied: for QR Code, Micro QR, Data Matrix, Aztec and PDF417 the
 *                            data bytes without ECI designators, so binary content survives; for
 *                            the other symbologies the characters of {@code text}. Never null.
 * @param addOn               the 2- or 5-digit EAN/UPC supplement when
 *                            {@link ReadOptions#eanAddOn(EanAddOn)} asked for it and one was read, else empty
 * @param details             the symbology identifier, the ECIs and the place in a split message. Never null
 */
public record BarcodeHit(
        String text,
        Symbology symbology,
        List<ImagePoint> corners,
        int orientationDegrees,
        double confidence,
        String attempt,
        byte[] bytes,
        String addOn,
        SymbolDetails details
) {
    public BarcodeHit {
        text = Objects.requireNonNull(text, "text");
        symbology = Objects.requireNonNull(symbology, "symbology");
        corners = corners == null ? List.of() : List.copyOf(corners);
        attempt = attempt == null ? "" : attempt;
        bytes = bytes == null ? textBytes(text) : bytes.clone();
        addOn = addOn == null ? "" : addOn;
        details = details == null ? SymbolDetails.of(identifier(symbology, text, addOn)) : details;
        if (orientationDegrees < -1 || orientationDegrees > 359) {
            throw new IllegalArgumentException("orientationDegrees must be -1 or 0..359");
        }
        if (Double.isNaN(confidence) || confidence < 0.0 || confidence > 1.0) {
            throw new IllegalArgumentException("confidence must be in [0, 1]");
        }
    }

    /** A hit with the details of its symbology alone. */
    public BarcodeHit(
            String text,
            Symbology symbology,
            List<ImagePoint> corners,
            int orientationDegrees,
            double confidence,
            String attempt,
            byte[] bytes,
            String addOn
    ) {
        this(text, symbology, corners, orientationDegrees, confidence, attempt, bytes, addOn, null);
    }

    /** A hit whose bytes are the characters of {@code text} and that has no add-on. */
    public BarcodeHit(
            String text,
            Symbology symbology,
            List<ImagePoint> corners,
            int orientationDegrees,
            double confidence,
            String attempt
    ) {
        this(text, symbology, corners, orientationDegrees, confidence, attempt, null, "", null);
    }

    /** A copy of the content bytes. */
    @Override
    public byte[] bytes() {
        return bytes.clone();
    }

    /** Equal when every component is, the bytes by content. */
    @Override
    public boolean equals(Object other) {
        return other instanceof BarcodeHit hit
                && text.equals(hit.text)
                && symbology == hit.symbology
                && corners.equals(hit.corners)
                && orientationDegrees == hit.orientationDegrees
                && Double.compare(confidence, hit.confidence) == 0
                && attempt.equals(hit.attempt)
                && Arrays.equals(bytes, hit.bytes)
                && addOn.equals(hit.addOn)
                && details.equals(hit.details);
    }

    @Override
    public int hashCode() {
        return Objects.hash(text, symbology, corners, orientationDegrees, confidence, attempt, Arrays.hashCode(bytes), addOn, details);
    }

    @Override
    public String toString() {
        return "BarcodeHit[text=" + text.length() + " chars"
                + ", symbology=" + symbology
                + ", corners=" + corners
                + ", orientationDegrees=" + orientationDegrees
                + ", confidence=" + confidence
                + ", attempt=" + attempt
                + ", bytes=" + bytes.length
                + (addOn.isEmpty() ? "" : ", addOn=" + addOn)
                + (details.identifier().isEmpty() ? "" : ", identifier=" + details.identifier())
                + "]";
    }

    /**
     * The identifier of ISO/IEC 15424 for a symbol whose decoder tells no more than its text: the modifier 0 of no check
     * required where the standard has one, but 4 for a Code 39 with characters only its full ASCII mode has, and 1 for an
     * ITF whose last digit is the check digit of the others, as zxing-cpp has them.
     */
    private static String identifier(Symbology symbology, String text, String addOn) {
        return switch (symbology) {
            case EAN_13, UPC_A, UPC_E -> addOn.isEmpty() ? "]E0" : "]E3";
            case EAN_8 -> addOn.isEmpty() ? "]E4" : "]E3";
            case CODE_128 -> "]C0";
            case CODE_39 -> code39Only(text) ? "]A0" : "]A4";
            case CODE_93 -> "]G0";
            case CODABAR -> "]F0";
            case ITF -> checkDigit(text) ? "]I1" : "]I0";
            case DATABAR, DATABAR_LIMITED, DATABAR_EXPANDED -> "]e0";
            case QR_CODE, MICRO_QR, RMQR -> "]Q1";
            case DATA_MATRIX -> "]d1";
            case AZTEC -> "]z0";
            case PDF_417, MICRO_PDF417 -> "]L2";
            case MAXICODE -> "]U0";
            case TELEPEN -> "]B0";
            default -> "";
        };
    }

    /** Whether every character is one Code 39 has without its full ASCII mode. A loop, not {@code chars()}, which Android has from API 24 only. */
    private static boolean code39Only(String text) {
        for (int i = 0; i < text.length(); i++) {
            if ("0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ-. $/+%*".indexOf(text.charAt(i)) < 0) {
                return false;
            }
        }
        return true;
    }

    /** Whether the last digit is the check digit of the others, weighed 3 and 1 from the right as in a GTIN. */
    private static boolean checkDigit(String digits) {
        int sum = 0;
        for (int i = digits.length() - 1, weight = 1; i >= 0; i--, weight = 4 - weight) {
            int digit = digits.charAt(i) - '0';
            if (digit < 0 || digit > 9) {
                return false;
            }
            sum += weight * digit;
        }
        return digits.length() > 1 && sum % 10 == 0;
    }

    /** ISO-8859-1 when every character fits in a byte, which holds for every linear reader; else UTF-8. */
    private static byte[] textBytes(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 0xFF) {
                return text.getBytes(StandardCharsets.UTF_8);
            }
        }
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }
}
