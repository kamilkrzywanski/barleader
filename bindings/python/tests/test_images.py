# SPDX-License-Identifier: Apache-2.0
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from PIL import Image, ImageOps

import barleader


class ImageTest(unittest.TestCase):
    def test_colour_contrast_in_aggressive_mode(self):
        qr = barleader.write("QR_CODE", "colour")
        gray = Image.frombytes("L", (qr.width, qr.height), qr.pixels)
        image = ImageOps.colorize(gray, (220, 20, 20), (20, 123, 20))
        self.assertEqual(image.convert("L").getextrema(), (80, 80))
        self.assertEqual(barleader.read(image, mode="fast", formats="QR_CODE"), [])
        for source in (image, image.convert("RGBA"), image.convert("P", palette=Image.Palette.ADAPTIVE)):
            with self.subTest(mode=source.mode):
                hit, = barleader.read(source, mode="aggressive", formats="QR_CODE")
                self.assertEqual((hit.format, hit.text), ("QR_CODE", "colour"))

    def test_pillow_rgba_budget(self):
        # Check the buffer entering the native call without decoding a 4 MP frame.
        cases = [
            ("RGB", "quick", 40, 1),
            ("RGB", "fast", 40, 1),
            ("L", "aggressive", 40, 1),
            ("RGB", "aggressive", 2000, 4),
            ("RGB", "aggressive", 2001, 1),
        ]
        for mode, speed, width, channels in cases:
            with self.subTest(mode=mode, speed=speed, width=width), patch.object(barleader, "_call") as call:
                barleader.read(Image.new(mode, (width, 2000)), mode=speed)
                function, _, _, pixels, size, w, h, stride, *_ = call.call_args.args
                expected = barleader._lib.bl_v1_read_rgba if channels == 4 else barleader._lib.bl_v1_read
                self.assertIs(function, expected)
                self.assertEqual((w, h, stride), (width, 2000, width * channels))
                self.assertEqual(size, len(pixels))
                self.assertEqual(size, stride * h)

    def test_aggressive_gray_and_raw_buffers_agree(self):
        qr = barleader.write("QR_CODE", "gray")
        gray = Image.frombytes("L", (qr.width, qr.height), qr.pixels)
        expected = barleader.read(qr, mode="aggressive")
        self.assertEqual([hit.text for hit in expected], ["gray"])
        self.assertEqual(barleader.read(gray, mode="aggressive"), expected)
        self.assertEqual(barleader.read(qr.pixels, qr.width, qr.height, mode="aggressive"), expected)
        view = memoryview(qr.pixels).cast("B", (qr.height, qr.width))
        self.assertEqual(barleader.read(view, mode="aggressive"), expected)

    def test_transparent_png(self):
        qr = barleader.write("QR_CODE", "transparent")
        gray = Image.frombytes("L", (qr.width, qr.height), qr.pixels)
        for mode in ("RGBA", "LA", "P"):
            with self.subTest(mode=mode), io.BytesIO() as png:
                if mode == "P":
                    # Both palette entries are black. Only index 1 is transparent.
                    image = gray.point(lambda v: int(v > 0), "P")
                    image.putpalette([0, 0, 0, 0, 0, 0])
                    image.save(png, "PNG", transparency=1)
                else:
                    image = Image.new(mode, gray.size)
                    image.putalpha(ImageOps.invert(gray))
                    image.save(png, "PNG")
                with Image.open(png) as decoded:
                    for speed in ("fast", "aggressive"):
                        with self.subTest(speed=speed):
                            hit, = barleader.read(decoded, mode=speed, formats="QR_CODE")
                            self.assertEqual(hit.text, "transparent")


class ExitCodeTest(unittest.TestCase):
    command = [sys.executable, "-m", "barleader.cli"]

    def test_miss_and_image_error(self):
        with tempfile.TemporaryDirectory() as folder:
            blank = Path(folder) / "blank.png"
            Image.new("L", (50, 50), 255).save(blank)
            miss = subprocess.run([*self.command, str(blank)], capture_output=True)
            self.assertEqual(miss.returncode, 1, miss.stderr)
            self.assertEqual(json.loads(miss.stdout), [])

            # A header alone trips Pillow's size check without allocating 200 MP.
            huge = Path(folder) / "oversize.pgm"
            huge.write_bytes(b"P5\n20000 10000\n255\n")
            error = subprocess.run([*self.command, str(huge)], capture_output=True)
            self.assertEqual(error.returncode, 2, error.stderr)
            self.assertIn(b"200000000", error.stderr)
            self.assertNotIn(b"Traceback", error.stderr)


if __name__ == "__main__":
    ExitCodeTest.command = [sys.argv.pop()]
    unittest.main(defaultTest="ExitCodeTest")
