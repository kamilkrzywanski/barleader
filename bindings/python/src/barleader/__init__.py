# SPDX-License-Identifier: Apache-2.0
"""Read barcodes from Pillow images and grayscale buffers. Write grayscale barcodes."""
from __future__ import annotations

import atexit
import ctypes as c
import os
import sys
import threading
from collections.abc import Iterable
from dataclasses import dataclass
from operator import index
from pathlib import Path

__all__ = ["Barcode", "GrayImage", "read", "write"]


@dataclass(frozen=True)
class Barcode:
    format: str
    text: str
    raw: bytes
    orientation: int
    confidence: float
    corners: tuple[tuple[float, float], ...]


@dataclass(frozen=True)
class GrayImage:
    pixels: bytes
    width: int
    height: int


_ptr = c.c_void_p
_int = c.c_int32
_hit = c.CFUNCTYPE(None, _ptr, c.c_char_p, _ptr, _int, _ptr, _int,
                   _int, c.c_double, c.POINTER(c.c_double), _int)
_image = c.CFUNCTYPE(None, _ptr, _ptr, _int, _int)


def _load():
    extension = {"darwin": "dylib", "linux": "so", "win32": "dll"}[sys.platform]
    lib = c.CDLL(str(Path(__file__).with_name("libbarleader." + extension)))
    lib.bl_abi_version.argtypes = []
    if lib.bl_abi_version() != 1:
        raise ImportError("Barleader requires native ABI 1")
    lib.bl_v1_create.argtypes = [c.POINTER(_ptr)]
    lib.bl_v1_destroy.argtypes = [_ptr]
    lib.bl_v1_read.argtypes = [_ptr, c.c_char_p, *([_int] * 7), c.c_char_p, _hit, _ptr]
    lib.bl_v1_read_rgba.argtypes = lib.bl_v1_read.argtypes
    lib.bl_v1_write.argtypes = [_ptr, c.c_char_p, c.c_char_p, _int, _int, _image, _ptr]
    return lib


_lib = _load()
_lock = threading.Lock()
_context = _ptr()
_pid = os.getpid()


@atexit.register
def _close():
    if os.getpid() == _pid and _context and _lock.acquire(blocking=False):
        try:
            _lib.bl_v1_destroy(_context)
            _context.value = None
        finally:
            _lock.release()


def _call(function, callback_type, convert, *args):
    if os.getpid() != _pid:
        raise RuntimeError("Use multiprocessing with spawn, or import barleader after fork")
    results = []
    errors = []

    @callback_type
    def accept(user, *fields):
        # ctypes would otherwise discard exceptions raised in the callback.
        try:
            results.append(convert(*fields))
        except BaseException as exc:
            errors.append(exc)

    with _lock:
        if not _context and _lib.bl_v1_create(c.byref(_context)):
            raise RuntimeError("Could not initialize Barleader")
        status = function(_context, *args, accept, None)
    if errors:
        raise errors[0]
    if status == -1:
        raise ValueError("Invalid input, format name or options")
    if status == -2:
        raise OverflowError("Rendered image exceeds 32 megapixels")
    if status < 0:
        raise RuntimeError("Native barcode operation failed")
    return results


def _barcode(name, text, n, raw, size, angle, score, xy, count):
    points = tuple((xy[i], xy[i + 1]) for i in range(0, 2 * count, 2))
    return Barcode(name.decode("ascii"), c.string_at(text, n).decode(), c.string_at(raw, size),
                   angle, score, points)


def write(format: str, text: str, *, scale: int = 4) -> GrayImage:
    """Render a BarcodeType as grayscale bytes, including the default quiet zones."""
    scale = index(scale)
    data = text.encode("utf-8")
    if not format.isascii() or not format.isidentifier() or not 1 <= scale <= 512 or len(data) > 8192:
        raise ValueError("Invalid format, scale or text length")

    def copy(pixels, width, height):
        return GrayImage(c.string_at(pixels, width * height), width, height)

    image, = _call(_lib.bl_v1_write, _image, copy, format.encode("ascii"), data, len(data), scale)
    return image


def _check_size(width, height):
    if width * height > 32_000_000:
        raise ValueError("Images above 32 megapixels exceed the supported input size")


def read(image, width: int | None = None, height: int | None = None, *,
         stride: int | None = None, mode: str = "fast", find_all: bool = False,
         formats: Iterable[str] | None = None, timeout_ms: int | None = None) -> list[Barcode]:
    """Decode a Pillow image, a 2D uint8 buffer or grayscale bytes with dimensions.

    For a flat buffer, stride is the row length in bytes, including any padding.
    Aggressive mode can use colour from Pillow images up to 4 MP.
    Mode is quick, fast or aggressive. The timeout is a soft budget in milliseconds.
    """
    use_rgba = False
    if isinstance(image, GrayImage):
        if any(v is not None for v in (width, height, stride)):
            raise ValueError("GrayImage already has dimensions")
        width, height, image = image.width, image.height, image.pixels
    if hasattr(image, "convert") and hasattr(image, "tobytes"):
        if any(v is not None for v in (width, height, stride)):
            raise ValueError("Pillow images already have dimensions")
        width, height = image.size
        _check_size(width, height)  # Reject large lazy images before allocating conversion buffers.
        bands = image.getbands()
        transparent = bands[-1] in ("A", "a") or "transparency" in image.info
        # The native colour retry only runs on small images in aggressive mode.
        use_rgba = (mode == "aggressive" and width * height <= 4_000_000
                    and (transparent or len(bands) > 1 or "P" in bands))
        if use_rgba:
            image = (image if image.mode == "RGBA" else image.convert("RGBA")).tobytes()
        elif transparent:
            from PIL import Image

            # PNG can store alpha in a separate band or in a transparency chunk.
            rgba = image.convert("RGBA")
            gray = Image.new("L", image.size, 255)
            gray.paste(rgba.convert("L"), mask=rgba.getchannel("A"))
            image = gray.tobytes()
        else:
            image = image.convert("L").tobytes()
    view = memoryview(image)
    if view.format != "B" or view.ndim not in (1, 2):
        raise ValueError("Expected grayscale uint8 data")
    if view.ndim == 2:
        if any(v is not None for v in (width, height, stride)):
            raise ValueError("2D buffers already have dimensions")
        height, width = view.shape
    if width is None or height is None:
        raise ValueError("A flat buffer requires width and height")
    width, height = index(width), index(height)
    row_bytes = 4 * width if use_rgba else width
    stride = row_bytes if stride is None else index(stride)
    if not (0 < row_bytes <= stride <= 2147483647 and height > 0
            and (height - 1) * stride + row_bytes <= view.nbytes <= 2147483647):
        raise ValueError("Invalid dimensions, stride or buffer length")
    _check_size(width, height)
    timeout = 0 if timeout_ms is None else index(timeout_ms)
    if timeout_ms is not None and not 0 < timeout <= 2147483647:
        raise ValueError("timeout_ms must be a positive 32-bit integer")
    names = b""
    if formats is not None:
        items = [formats] if isinstance(formats, str) else list(formats)
        if not items or not all(isinstance(s, str) and s.isascii() and s.isidentifier() for s in items):
            raise ValueError("Expected one or more format names")
        names = ",".join(items).encode("ascii")
    code = ("fast", "quick", "aggressive").index(mode)
    pixels = image if isinstance(image, bytes) else view.tobytes()
    read_pixels = _lib.bl_v1_read_rgba if use_rgba else _lib.bl_v1_read
    return _call(read_pixels, _hit, _barcode, pixels, len(pixels), width, height,
                 stride, code, int(bool(find_all)), timeout, names)
