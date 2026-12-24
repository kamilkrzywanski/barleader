# Barleader for Python

Python 3.10+ and a wheel for your platform. The native reader is included.
On Intel and Apple Silicon, the release wheels and standalone CLI require
**macOS 15 or later**. The bundled native libraries determine the minimum
even when the CLI launcher reports an earlier version.

Install the wheel with pip. For image files install Pillow as well.

```python
import barleader
from PIL import Image

with Image.open("sheet.png") as image:
    for code in barleader.read(image, find_all=True, formats=["QR_CODE", "EAN_13"]):
        print(code.format, code.text, code.corners)
```

The base package has no Python dependencies. Pass a two-dimensional uint8
buffer (including a NumPy grayscale array), or call
`barleader.read(pixels, width, height, stride=bytes_per_row)` with a flat
8-bit grayscale buffer. Black is 0. For RGB arrays first convert to grayscale.

With Pillow images, `mode="aggressive"` can use colour contrast to read codes
that disappear in grayscale. This applies to colour or transparent images
up to 4,000,000 pixels. It uses a temporary RGBA buffer (four bytes per
pixel). Larger images, grayscale inputs without transparency, and the
`quick` and `fast` (default) modes use grayscale. Transparent pixels are
composited over white in all modes.

Optional timeout_ms sets a positive soft deadline. Format
names follow the Java Symbology enum. The result is a list, empty on a miss.
Each Barcode includes format, text, raw bytes, orientation in degrees,
confidence and (x, y) corners. The CLI uses `barleader --all image.png`
and emits JSON. Exit codes are 0 on a hit, 1 on a miss and 2 for input errors,
including images rejected by Pillow or the 32 MP limit.

This preview serializes calls within one process. Use spawn for multiprocessing.
Input is copied. The native heap limit is 512 MiB, input is limited to 32 MP
for reads and writes. Crop large images when possible.

## Generate a barcode

```python
import barleader
from PIL import Image

qr = barleader.write("QR_CODE", "Hello 🍋", scale=5)
assert barleader.read(qr)[0].text == "Hello 🍋"
Image.frombytes("L", (qr.width, qr.height), qr.pixels).save("qr.png")
```

The writer accepts a BarcodeType name and a string of up to 8192 UTF-8 bytes.
Individual formats can have lower limits. GrayImage includes quiet zones.
Pillow is optional for generating and decoding pixels in memory.
