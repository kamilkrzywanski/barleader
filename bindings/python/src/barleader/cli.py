# SPDX-License-Identifier: Apache-2.0
import argparse
import json
import sys

from barleader import read


def main():
    parser = argparse.ArgumentParser(description="Read barcodes from an image as JSON")
    parser.add_argument("image")
    parser.add_argument("--all", action="store_true", help="find multiple symbols")
    parser.add_argument("--mode", choices=["quick", "fast", "aggressive"], default="fast")
    parser.add_argument("--format", action="append", dest="formats")
    args = parser.parse_args()
    try:
        from PIL import Image
    except ImportError:
        parser.error("Install barleader[images] to read files")
    try:
        with Image.open(args.image) as image:
            hits = read(image, mode=args.mode, find_all=args.all, formats=args.formats)
    except (Image.DecompressionBombError, OSError, ValueError, RuntimeError, OverflowError) as error:
        parser.error(str(error))
    print(json.dumps([dict(format=h.format, text=h.text, corners=h.corners,
                           orientation=h.orientation, confidence=h.confidence,
                           raw_hex=h.raw.hex()) for h in hits]))
    return 0 if hits else 1


if __name__ == "__main__":
    sys.exit(main())
