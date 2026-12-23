# Barleader for .NET

Read and generate barcodes in .NET 8 or later without installing Java.
The package includes the native SDK for Linux (glibc 2.34+), macOS 15+
on x64 and ARM64, and Windows x64. Alpine/musl is unsupported.

```sh
dotnet add package Barleader --version 0.6.1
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

## Build and test from the repository root

```sh
python3 bindings/fetch-sdk.py bindings/dotnet/runtimes
dotnet pack bindings/dotnet/src -c Release -o target/nuget
dotnet restore bindings/dotnet/tests --source target/nuget
dotnet run --project bindings/dotnet/tests --no-restore
```

## Publish from GitHub Actions

Create a Trusted Publishing policy on nuget.org for repository owner
`kamilkrzywanski`, repository `barleader`, workflow `dotnet.yml`, environment
`nuget`. Limit the scope to `Barleader`, including new packages for the first
release. Restrict the GitHub environment to master.

After merging, run the .NET package workflow on master. Enable publish and
confirm the NuGet profile name (default `kamilkrzywanski`) in nuget_user. The job obtains a
short-lived key through OIDC and pushes the very same .nupkg tested on five
runners. PRs and ordinary manual runs only build and test. No new tag is needed.
