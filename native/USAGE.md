# Barleader C ABI 1

Use the archive for the target operating system and CPU. Keep libbarleader
and blengine together. Link only to libbarleader. The engine is private
and must come from the same build. Neither Java nor Python is required.

The release libraries for Intel and Apple Silicon require macOS 15 or later.
On Alpine Linux x64 use the linux-musl-x86_64 archive.

The archive includes the public header and a C example. From the extracted
directory, compile and run it using one of these commands.

- Linux or macOS with a C compiler
  ```sh
  cc roundtrip.c -L. -lbarleader -Wl,-rpath,"$PWD" -o roundtrip
  ./roundtrip
  ```
- Windows x64 in a Visual Studio developer shell
  ```bat
  cl roundtrip.c barleader.lib
  roundtrip.exe
  ```

## Calling from another language

Use the platform C calling convention. Bind the functions declared in
barleader.h. Compare bl_abi_version() with BL_ABI_VERSION before creating
a context. The ABI number is independent of the package version.

1. Call bl_v1_create once. Reuse the opaque handle. Each context has a
   native runtime with a 512 MiB heap ceiling. Serialize use of each handle.
2. Pass grayscale pixels to bl_v1_read or RGBA pixels to bl_v1_read_rgba.
   The callback receives UTF-8 text and raw payload separately, with byte
   counts. A zero return means no hits. Keep the pixels unchanged until
   the call returns.
3. Pass UTF-8 text to bl_v1_write. Its callback receives an 8-bit image
   with black modules on white, no caption, one byte per pixel and no row
   padding. Linear bars are 60 modules high. A scale of 4 is a good start.
4. Keep the input buffers, callbacks and user pointer alive until the call
   returns. Copy data from each callback before returning from it. Destroy
   the context with bl_v1_destroy after the last operation.

Both operations run synchronously. BL_INVALID means an invalid argument,
unsupported format or unencodable content. BL_TOO_LARGE means the rendered
image would exceed the pixel limit. BL_FAILURE signals an internal error.

For reading, pass an empty string for defaults or names such as
`QR_CODE,EAN_13,ITF`. For writing, use a single BarcodeType name, e.g.
`QR_CODE`, `AZTEC`, `PDF_417`, `DATA_MATRIX`, `EAN_13` or `CODE_128`.
The reader and writer support different sets of formats. See Symbology.java
and BarcodeType.java in the matching source release.

## RGBA input

The optional bl_v1_read_rgba entry point is available in SDK builds from
0.6.2. When supporting earlier ABI 1 releases, check for the symbol or
use bl_v1_read with grayscale input.

Supply straight 8-bit red, green, blue and alpha bytes in that order.
The reader composites pixels onto white. The stride is in bytes and must
be at least `4 * width`. The accessible size must cover the last pixel
of the last row. Any trailing padding on that row is optional.

```c
int count = bl_v1_read_rgba(ctx, rgba, size, width, height, stride,
                            BL_AGGRESSIVE, 0, 0, "QR_CODE", on_hit, user);
```

All modes read a grayscale plane derived from RGBA. On images up to four
million pixels, aggressive mode can also use colour differences to recover
symbols that have little contrast in grayscale. The reader can sample the
original pixels again during this step. It does not retain them after the
call. The pixel limit, callbacks and return codes match bl_v1_read.

## Build from the repository root

Set GRAALVM_HOME to GraalVM Community JDK 21 with Native Image. Install the
platform C toolchain, including Clang and MSVC on Windows. Use Bash (Git
Bash on Windows). The native module builds independently of the Python wheel.

```sh
bash native/build-library.sh
bash native/test-sdk.sh target/native/sdk
```
