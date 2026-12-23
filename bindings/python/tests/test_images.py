# SPDX-License-Identifier: Apache-2.0
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from PIL import Image, ImageOps

import barleader


class ImageTest(unittest.TestCase):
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
                    hit, = barleader.read(decoded, formats="QR_CODE")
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
