# Barleader for .NET

Read and generate barcodes in .NET 8 or later without installing Java.
The package includes the native SDK for Linux (glibc 2.34+) and macOS 15+
on x64 and ARM64, Alpine Linux 3.18+ on x64, and Windows x64. Alpine on
ARM64 is unsupported.

```sh
dotnet add package Barleader
```

```csharp
using Barleader;
using var reader = new BarcodeReader();
var qr = reader.Write("QR_CODE", "Zażółć 🍋", scale: 5);
foreach (var code in reader.Read(qr, new ReadOptions(FindAll: true)))
    Console.WriteLine($"{code.Format} {code.Text}");
```

Pass a byte array to `reader.Read(pixels, width, height, options, stride)`.
Pixels are 8-bit grayscale, black is zero, stride is in bytes and defaults
to width. A miss returns an empty list. Each hit includes raw bytes, angle,
confidence and corner coordinates. Options select Fast, Quick or Aggressive,
a format filter such as `new[] { "QR_CODE", "EAN_13" }`, multiple hits and
a soft timeout in milliseconds (0 uses the mode default).

Write accepts a BarcodeType name, text up to 8192 UTF-8 bytes within the
format limits, and scale 1..512. The returned grayscale image includes
quiet zones. Read and write are limited to 32 MP. Calls on one reader are
serialized. Reuse it and dispose it after the last operation.

## Read an image file

Install the optional decoder with `dotnet add package SixLabors.ImageSharp`.
This example composites transparent pixels onto white before converting to
one byte per pixel.

```csharp
using Barleader;
using SixLabors.ImageSharp;
using SixLabors.ImageSharp.PixelFormats;
using SixLabors.ImageSharp.Processing;

using var image = Image.Load<Rgba32>("label.png");
image.Mutate(x => x.AutoOrient().BackgroundColor(Color.White));
using var gray = image.CloneAs<L8>();
var pixels = new byte[checked(gray.Width * gray.Height)];
gray.CopyPixelDataTo(pixels);

using var reader = new BarcodeReader();
foreach (var code in reader.Read(pixels, gray.Width, gray.Height))
    Console.WriteLine($"{code.Format} {code.Text}");
```
