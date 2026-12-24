# SPDX-License-Identifier: Apache-2.0
"""Check the charsets embedded in the installed native engine."""
import base64
import unittest

import barleader


# QR version 1-L, mask 0. Each symbol contains one explicit ECI assignment
# followed by a byte segment. Fixed matrices keep the test independent of
# the native writer's choice of ECI. Bits run left to right, MSB first.
# Assignment, payload in hex, expected text, packed 21 x 21 modules.
VECTORS = [
    (0, "82", "é",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/Yn7hM1uitQBKfsqIBqq/vc8Fe6upct0xGusiMFRF/uq4A="),
    (1, "e9", "é",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YhjREvqiPKROs2roBqq/rc8FO4upct0RGuoiMFBF/qq4A="),
    (2, "82", "é",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YnqBMK8iqiRKO8qIBKq/pc8Fu7urct0xGuoiMFxF/uq4A="),
    (3, "e9", "é",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YhyxEQ4iI4BO9mroBKq/tc8F+5urct0RGusiMFhF/qq4A="),
    (4, "a3", "Ł",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YiQxMyiiLABKdirIB6q/vc8Fe6uvc90xGusiMFBF/uq4A="),
    (5, "a1", "Ħ",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YiKBMJkiOghKDsroBqq/rc8FO4uvc90BGusiMFxF/oq4A="),
    (6, "c0", "Ā",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YnbhEk4it7xKLmqoBKq/pc8Fu7upc90RGuqiMFhF/uq4A="),
    (7, "cf", "Я",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/Yi4xEOiiv7hGWmrIBaq/vc8Fu5upc90BGuqiMFBF/oq4A="),
    (8, "d4", "ش",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YlgREYgjqThCj+qoBqq/rc8FO6utcl0BGuuiMFRF/qq4A="),
    (9, "d9", "Ω",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/Yg6xEmyjq6xOTwroBqq/vc8Fu4urcl0hGuuiMFRF/oq4A="),
    (10, "e0", "א",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/Yn4RE6wiLpxKdqqoBaq/vc8F+7uvcl0BGusiMFBF/uq4A="),
    (11, "d0", "Ğ",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YgYhEswjqgBKf4qoBqq/vc8FO5uvcl0RGuuiMFBF/uq4A="),
    (12, "af", "Ŋ",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YihxM66iMixGKurIB6q/rc8Fe6uvc10BGuqiMFhF/uq4A="),
    (13, "a1", "ก",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YkQRM5yiNQRKN4roBaq/pc8Fu4urc10hGuoiMFxF/oq4A="),
    (15, "cc", "Ģ",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YnJhEDuitQhGvqqoBKq/rc8Fe5uvc10hGusiMFRF/sq4A="),
    (16, "a1", "Ḃ",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/Yg5BMQ0iKxRKTkroBaq/tc8F+6utct0xEusiMFxF/oq4A="),
    (17, "a4", "€",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YmChMykiOCRCkkqoBKq/rc8F+4upct0REuqiMFxF/sq4A="),
    (18, "aa", "Ș",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YgihMO+iIChOyiqIBKq/vc8F+7uvct0xEusiMFBF/qq4A="),
    (20, "938c", "東",
     "/iv8EFBuqLt0FdulrsE5B/qv4BQA764hQqvBldqae6+xdIBRO/si8FhGuqq90qourcsFu5/pc4A="),
    (21, "a3", "Ł",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/Yk7BMeuiIoxKFirIB6q/vc8Fe4utc90BEuuiMFRF/uq4A="),
    (22, "df", "Я",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YhxhEAijoIxGvkrIB6q/rc8Fu7uvc90REuqiMFxF/qq4A="),
    (23, "80", "€",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YlgxMHkisahKz6qoBqq/tc8F+5uvc90xEuoiMFRF/qq4A="),
    (24, "d4", "ش",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/YjohEbijuyxCI+qoBqq/tc8F+6upcl0xEusiMFRF/oq4A="),
    (25, "0141", "Ł",
     "/iv8EFBuqLt0FdulrsE5B/qv4BQA764kharJxcvyO68hdoBhC/ui8FhIuqrl0aourcsF+5/vc4A="),
    (26, "f09f9880", "😀",
     "/iv8EFBuqLt0FdulrsE5B/qv4BQA764gCqmVxdc4e6T9coBBu/sj8FhnusrF0asutbsFut/rY4A="),
    (27, "41", "A",
     "/lv8E5Butrt0pduirsEFB/qv4BsA7/Yi6RAD8ioqRKf2roBqq/vc8FO5upcl0xEuoiMFxF/oq4A="),
    (28, "b4fa", "測",
     "/iv8EFBuqLt0FdulrsE5B/qv4BQA764gxKvTndMLOyBlcoBhG/qjcFhOuuqV0aouvcsFu5/pc4A="),
    (29, "d6d0", "中",
     "/iv8EFBuqLt0FdulrsE5B/qv4BQA764jQ6nWrduxOyIrcIBxG/oj8FhIuqq106oupcsFe5/tc4A="),
    (30, "c7d1", "한",
     "/iv8EFBuqLt0FdulrsE5B/qv4BQA764iSKnVvcsauy2hdIBRG/sj8FxLusr10KoupcsFu5/rc4A="),
    (31, "8140", "丂",
     "/iv8EFBuqLt0FdulrsE5B/qv4BQA764lyav8pcrCO6StdoBxC/si8FBJuoq106outcsF+5/vc4A="),
    (32, "9439fc36", "😀",
     "/iv8EFBuqLt0FdulrsE5B/qv4BQA764ij6ul/d7iuyLtcoBxq/ojcFBuusrt063uvfMFuV/va4A="),
    (33, "4101", "Ł",
     "/iv8EFBuqLt0FdulrsE5B/qv4BQA764kIKjvpcozO69tdoBxK/qi8FBIuurt0KrupcsFO5/rc4A="),
    (34, "0001f600", "😀",
     "/iv8EFBuqLt0FdulrsE5B/qv4BQA764mTqqDhc7Iu6oncoBRq/oi8Fhruort0KnupbMF+h/paYA="),
    (35, "00f60100", "😀",
     "/iv8EFBuqLt0FdulrsE5B/qv4BQA764iJKqCxc9Cu6c5coBhm/sjcFBhuuqN0qruvasFep/rb4A="),
    (170, "41", "A",
     "/iv8EFBuqLt0FdulrsE5B/qv4BQA764jxKqAhc8Ku7andgBxD/oikFxKuort0aquvckFu5/rc4A="),
    (899, "ff", "ÿ",
     "/iv8EFBuqLt0FdulrsE5B/qv4BQA764kp6qVhc6Du5apdoBRG/qjEFhFuurN0aqurckF+5/vc4A="),
]


def render(encoded):
    packed = base64.b64decode(encoded)
    scale = 4
    width = (21 + 8) * scale
    pixels = bytearray([255]) * (width * width)
    for i in range(21 * 21):
        if packed[i // 8] & (128 >> (i % 8)):
            y, x = divmod(i, 21)
            for row in range(scale):
                start = ((y + 4) * scale + row) * width + (x + 4) * scale
                pixels[start:start + scale] = bytes(scale)
    return bytes(pixels), width


class EciTest(unittest.TestCase):
    def test_native_decoding(self):
        # TextDecoder.known, including aliases and binary data.
        self.assertEqual({v[0] for v in VECTORS}, (set(range(36)) - {14, 19}) | {170, 899})
        for assignment, payload, expected, encoded in VECTORS:
            with self.subTest(eci=assignment):
                pixels, width = render(encoded)
                hit, = barleader.read(pixels, width, width, formats="QR_CODE")
                self.assertEqual(hit.raw, bytes.fromhex(payload))
                self.assertEqual(hit.text, expected)
