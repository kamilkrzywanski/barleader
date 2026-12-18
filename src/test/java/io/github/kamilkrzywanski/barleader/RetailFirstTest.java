/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Without findAll, fast and aggressive mode read the EAN/UPC of the original before its matrix symbols:
 * an image with a QR code beside an EAN-13 returns the EAN-13, and one with a PDF417 beside a Code 128
 * still the PDF417. Quick mode returns the matrix symbol, and with findAll nothing changes.
 */
class RetailFirstTest {

    @Test
    void anEanBesideAQrCodeComesFirst() {
        BufferedImage both = beside(BarcodeWriter.encode(BarcodeType.QR_CODE, "https://example.com/item/42").toImage(6),
                BarcodeWriter.encode(BarcodeType.EAN_13, "5901234123457").toImage(4));
        for (BarcodeReader reader : new BarcodeReader[]{BarcodeReader.sequential(), BarcodeReader.parallel()}) {
            assertEquals(List.of("EAN_13|5901234123457"), texts(reader.read(both, ReadOptions.fast())));
            assertEquals(Set.of("EAN_13|5901234123457", "QR_CODE|https://example.com/item/42"),
                    new TreeSet<>(texts(reader.read(both, ReadOptions.fast().findAll(true)))));
            assertEquals(List.of("EAN_13|5901234123457"), texts(reader.read(both, ReadOptions.aggressive())));
            assertEquals(Set.of("EAN_13|5901234123457", "QR_CODE|https://example.com/item/42"),
                    new TreeSet<>(texts(reader.read(both, ReadOptions.aggressive().findAll(true)))));
            assertEquals(List.of("QR_CODE|https://example.com/item/42"), texts(reader.read(both, ReadOptions.quick())));
        }
    }

    @Test
    void anEanBesideAQrCodeComesFirstOnAPhotoTurnedBy90Degrees() {
        BufferedImage both = turned(beside(BarcodeWriter.encode(BarcodeType.QR_CODE, "https://example.com/item/42").toImage(6),
                BarcodeWriter.encode(BarcodeType.EAN_13, "5901234123457").toImage(4)));
        for (BarcodeReader reader : new BarcodeReader[]{BarcodeReader.sequential(), BarcodeReader.parallel()}) {
            assertEquals(List.of("EAN_13|5901234123457"), texts(reader.read(both, ReadOptions.fast())));
            assertEquals(List.of("EAN_13|5901234123457"), texts(reader.read(both, ReadOptions.aggressive())));
            assertEquals(Set.of("EAN_13|5901234123457", "QR_CODE|https://example.com/item/42"),
                    new TreeSet<>(texts(reader.read(both, ReadOptions.fast().findAll(true)))));
        }
    }

    @Test
    void otherLinearCodesStillComeAfterTheMatrixSymbols() {
        BufferedImage both = beside(BarcodeWriter.encode(BarcodeType.PDF_417, "DL 12345678 DOE JOHN").toImage(3),
                BarcodeWriter.encode(BarcodeType.CODE_128, "ABC-123456").toImage(3));
        for (BarcodeReader reader : new BarcodeReader[]{BarcodeReader.sequential(), BarcodeReader.parallel()}) {
            assertEquals(List.of("PDF_417|DL 12345678 DOE JOHN"), texts(reader.read(both, ReadOptions.fast())));
            assertEquals(List.of("PDF_417|DL 12345678 DOE JOHN"), texts(reader.read(both, ReadOptions.aggressive())));
        }
    }

    @Test
    void aMatrixSymbolAloneStillReads() {
        BufferedImage qr = beside(BarcodeWriter.encode(BarcodeType.QR_CODE, "only a QR code").toImage(6), null);
        assertEquals(List.of("QR_CODE|only a QR code"), texts(BarcodeReader.sequential().read(qr, ReadOptions.fast())));
    }

    private static List<String> texts(List<BarcodeHit> hits) {
        return hits.stream().map(hit -> hit.symbology() + "|" + hit.text()).toList();
    }

    /** {@code image} turned by 90 degrees clockwise. */
    private static BufferedImage turned(BufferedImage image) {
        BufferedImage out = new BufferedImage(image.getHeight(), image.getWidth(), BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                out.setRGB(image.getHeight() - 1 - y, x, image.getRGB(x, y));
            }
        }
        return out;
    }

    private static BufferedImage beside(BufferedImage left, BufferedImage right) {
        int width = left.getWidth() + (right == null ? 0 : right.getWidth()) + 120;
        int height = Math.max(left.getHeight(), right == null ? 0 : right.getHeight()) + 80;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, width, height);
        g.drawImage(left, 40, 40, null);
        if (right != null) {
            g.drawImage(right, left.getWidth() + 80, 40, null);
        }
        g.dispose();
        return image;
    }
}
