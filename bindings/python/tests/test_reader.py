# SPDX-License-Identifier: Apache-2.0
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import unittest

from PIL import Image

import barleader


RESOURCES = Path(__file__).resolve().parents[3] / "src/test/resources"
QR = RESOURCES / "official/qrcode-1/13.png"
TEXT = QR.with_suffix(".txt").read_text().strip()


class ReaderTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        with Image.open(QR) as image:
            cls.image = image.convert("L")

    def test_pillow_and_stride(self):
        image = self.image
        hit, = barleader.read(image, formats=["QR_CODE"], timeout_ms=5000)
        self.assertEqual((hit.format, hit.text, hit.raw), ("QR_CODE", TEXT, TEXT.encode()))
        self.assertEqual(len(hit.corners), 4)
        padded = Image.new("L", (image.width + 3, image.height))
        padded.paste(image)
        self.assertEqual([hit], barleader.read(padded.tobytes()[:-3], *image.size,
                                              stride=padded.width, formats="QR_CODE"))

    def test_replayed_labels(self):
        folder = RESOURCES / "replay"
        for line in (folder / "manifest.tsv").read_text(encoding="ascii").splitlines():
            name, fmt, text = line.split("\t")
            with self.subTest(name=name), Image.open(folder / name) as image:
                hits = barleader.read(image, mode="fast", find_all=True, timeout_ms=120000)
                expected = [] if fmt == "-" else [(fmt, text, text.encode("ascii"))]
                self.assertEqual(expected, [(hit.format, hit.text, hit.raw) for hit in hits])

    def test_multiple(self):
        with Image.open(QR.with_name("1.png")) as other:
            sheet = Image.new("L", (other.width + self.image.width + 80,
                                    max(other.height, self.image.height) + 60), 255)
            sheet.paste(other, (20, 20))
            sheet.paste(self.image, (other.width + 60, 20))
        hits = barleader.read(sheet, find_all=True, mode="aggressive", formats="QR_CODE")
        expected = QR.with_name("1.txt").read_text().strip()
        self.assertEqual({TEXT, expected}, {hit.text for hit in hits})

    def test_buffer_on_worker_threads(self):
        view = memoryview(self.image.tobytes()).cast("B", self.image.size[::-1])
        with ThreadPoolExecutor(3) as pool:
            results = list(pool.map(barleader.read, [view] * 8))
        self.assertEqual([TEXT] * 8, [r[0].text for r in results])

    def test_blank_and_filter(self):
        self.assertEqual([], barleader.read(bytes(10000), 100, 100))
        self.assertEqual([], barleader.read(self.image, mode="quick", formats="EAN_13"))

    def test_invalid_inputs(self):
        for args in [(b"", 1, 1), (b"abc", 2, 2), (b"a", 1 << 32, 1)]:
            with self.assertRaises(ValueError):
                barleader.read(*args)
        for kwargs in [dict(timeout_ms=-1), dict(stride=1), dict(formats=[]),
                       dict(formats=["QR_CODE\0ITF"]), dict(formats=["UNKNOWN"])]:
            with self.assertRaises(ValueError):
                barleader.read(b"abcd", 2, 2, **kwargs)

    def test_write_and_read(self):
        for name, text in [("QR_CODE", "Zażółć 🍋"), ("EAN_13", "5901234123457"),
                           ("DATA_MATRIX", "hello"), ("CODE_128", "AB123")]:
            with self.subTest(format=name):
                image = barleader.write(name, text)
                self.assertEqual(len(image.pixels), image.width * image.height)
                hit, = barleader.read(image, formats=name)
                self.assertEqual((hit.format, hit.text), (name, text))

    def test_invalid_write(self):
        for name, text in [("UNKNOWN", "123"), ("EAN_13", "xyz"), ("QR_CODE\0", "hi")]:
            with self.assertRaises(ValueError):
                barleader.write(name, text)
        with self.assertRaises(OverflowError):
            barleader.write("QR_CODE", "big", scale=512)
