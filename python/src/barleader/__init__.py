# SPDX-License-Identifier: Apache-2.0
"""Read one or more barcodes from an 8-bit grayscale image."""
from __future__ import annotations

import atexit
import ctypes as c
import os
import struct
import sys
import threading
from collections.abc import Iterable
from dataclasses import dataclass
from operator import index
from pathlib import Path

__all__ = ["Barcode", "read"]


@dataclass(frozen=True)
class Barcode:
    format: str
    text: str
    raw: bytes
    orientation: int
    confidence: float
    corners: tuple[tuple[float, float], ...]


def _load():
    extension = {"darwin": "dylib", "linux": "so", "win32": "dll"}[sys.platform]
    lib = c.CDLL(str(Path(__file__).with_name("libbarleader." + extension)))
    ptr = c.c_void_p
    ref = c.POINTER(ptr)
    lib.graal_create_isolate.argtypes = [ptr, ref, ref]
    lib.graal_attach_thread.argtypes = [ptr, ref]
    lib.graal_detach_thread.argtypes = [ptr]
    lib.graal_tear_down_isolate.argtypes = [ptr]
    lib.bl_decode.argtypes = [ptr, c.c_char_p, *([c.c_int] * 7), c.c_char_p, ptr, c.c_int]
    return lib


_lib = _load()
_lock = threading.Lock()
_isolate = c.c_void_p()
_pid = os.getpid()


def _check(status):
    if status:
        raise RuntimeError(f"GraalVM isolate error {status}")


@atexit.register
def _close():
    if os.getpid() == _pid and _isolate and _lock.acquire(blocking=False):
        try:
            thread = c.c_void_p()
            _check(_lib.graal_attach_thread(_isolate, c.byref(thread)))
            _check(_lib.graal_tear_down_isolate(thread))
            _isolate.value = None
        finally:
            _lock.release()


def _decode(*args):
    # A Graal isolate thread belongs to one OS thread. Never cache it across calls.
    if os.getpid() != _pid:
        raise RuntimeError("Use multiprocessing with spawn, or import barleader after fork")
    with _lock:
        thread = c.c_void_p()
        if not _isolate:
            _check(_lib.graal_create_isolate(None, c.byref(_isolate), c.byref(thread)))
        else:
            _check(_lib.graal_attach_thread(_isolate, c.byref(thread)))
        try:
            result = c.create_string_buffer(1024 * 1024)
            size = _lib.bl_decode(thread, *args, result, len(result))
        finally:
            _check(_lib.graal_detach_thread(thread))
    if size == -1:
        raise ValueError("Invalid image, format name or read option")
    if size == -2:
        raise OverflowError("Combined barcode results exceed 1 MiB")
    if size < 0:
        raise RuntimeError("Native barcode reader failed")
    return result[:size]


def _unpack(data):
    pos = 0

    def take(fmt):
        nonlocal pos
        values = struct.unpack_from(fmt, data, pos)
        pos += struct.calcsize(fmt)
        return values

    def field():
        nonlocal pos
        length, = take(">I")
        pos += length
        return data[pos - length:pos]

    hits = []
    count, = take(">I")
    for _ in range(count):
        name, text, raw = field().decode(), field().decode(), field()
        angle, score, n = take(">idI")
        points = tuple(take(">dd") for _ in range(n))
        hits.append(Barcode(name, text, raw, angle, score, points))
    return hits


def read(image, width: int | None = None, height: int | None = None, *,
         stride: int | None = None, mode: str = "fast", find_all: bool = False,
         formats: Iterable[str] | None = None, timeout_ms: int | None = None) -> list[Barcode]:
    """Decode a Pillow image, a 2D uint8 buffer or grayscale bytes with dimensions.

    For a flat buffer, stride is the row length in bytes, including any padding.
    Mode is quick, fast or aggressive. The timeout is a soft budget in milliseconds.
    """
    if hasattr(image, "convert") and hasattr(image, "tobytes"):
        if any(v is not None for v in (width, height, stride)):
            raise ValueError("Pillow images already have dimensions")
        width, height = image.size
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
    stride = width if stride is None else index(stride)
    if not (0 < width <= stride <= 2147483647 and height > 0
            and (height - 1) * stride + width <= view.nbytes <= 2147483647):
        raise ValueError("Invalid dimensions, stride or buffer length")
    if width * height > 32_000_000:
        raise ValueError("Images above 32 megapixels exceed the supported input size")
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
    return _unpack(_decode(pixels, len(pixels), width, height, stride, code,
                           int(bool(find_all)), timeout, names))
