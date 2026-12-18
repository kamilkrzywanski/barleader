/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0
package io.github.kamilkrzywanski.barleader.encode;

import org.junit.jupiter.api.Test;

import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The dates and times of the GS1 AIs are checked by hand, because Android has java.time from API 26
 * only: they accept what the strict java.time patterns they replaced accepted, and nothing else.
 */
class Gs1DateTimeTest {
    private static final DateTimeFormatter YYMMDD = strict("uuMMdd");
    private static final DateTimeFormatter YYMMDDHHMM = strict("uuMMddHHmm");
    private static final DateTimeFormatter AI_8008 = new DateTimeFormatterBuilder().parseStrict()
            .appendPattern("uuMMddHH").optionalStart().appendPattern("mm").optionalStart().appendPattern("ss")
            .optionalEnd().optionalEnd().toFormatter().withResolverStyle(ResolverStyle.STRICT);

    private static final String[] YEARS = {"00", "01", "04", "23", "24", "96", "99"};
    private static final String[] HOURS = {"00", "09", "23", "24", "25", "99"};
    private static final String[] MINUTES = {"00", "30", "59", "60", "99"};
    private static final int[] DAYS = {0, 1, 9, 28, 29, 30, 31, 32};

    @Test
    void yymmdd() {
        for (int year = 0; year <= 99; year++) {
            for (int month = 0; month <= 13; month++) {
                for (int day = 0; day <= 32; day++) {
                    String data = String.format("%02d%02d%02d", year, month, day);
                    assertEquals(parses(YYMMDD, data), Gs1.dateTime(data, 6, 6), data);
                }
            }
        }
    }

    @Test
    void yymmddhhmm() {
        for (String date : dates()) {
            for (String hour : HOURS) {
                for (String minute : MINUTES) {
                    String data = date + hour + minute;
                    assertEquals(parses(YYMMDDHHMM, data), Gs1.dateTime(data, 10, 10), data);
                }
            }
        }
    }

    @Test
    void productionDateAndTime() {
        for (String date : dates()) {
            for (String hour : HOURS) {
                check8008(date + hour);
                check8008(date + hour.charAt(0));
                for (String minute : MINUTES) {
                    check8008(date + hour + minute);
                    check8008(date + hour + minute.charAt(0));
                    for (String second : MINUTES) {
                        check8008(date + hour + minute + second);
                    }
                }
            }
        }
        check8008("2506301230451");
        check8008("2506");
    }

    @Test
    void notDigits() {
        for (String data : new String[]{"25O630", "+50630", "25-630", " 50630", "2506 1", "25063１", "", "2506300"}) {
            assertEquals(parses(YYMMDD, data), Gs1.dateTime(data, 6, 6), data);
        }
    }

    private static void check8008(String data) {
        assertEquals(parses(AI_8008, data), Gs1.dateTime(data, 8, 12), data);
    }

    private static String[] dates() {
        String[] out = new String[YEARS.length * 14 * DAYS.length];
        int n = 0;
        for (String year : YEARS) {
            for (int month = 0; month <= 13; month++) {
                for (int day : DAYS) {
                    out[n++] = year + String.format("%02d%02d", month, day);
                }
            }
        }
        return out;
    }

    private static DateTimeFormatter strict(String pattern) {
        return new DateTimeFormatterBuilder().parseStrict().appendPattern(pattern).toFormatter().withResolverStyle(ResolverStyle.STRICT);
    }

    private static boolean parses(DateTimeFormatter formatter, String data) {
        try {
            formatter.parse(data);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }
}
