// SPDX-License-Identifier: Apache-2.0
using Barleader;

static void Require(bool ok)
{
    if (!ok) throw new Exception("Unexpected barcode result");
}

static void Reject<T>(Action action) where T : Exception
{
    try { action(); }
    catch (T) { return; }
    throw new Exception($"Expected {typeof(T)}");
}

using var reader = new BarcodeReader();
foreach (var (format, text) in new[] { ("QR_CODE", "Zażółć 🍋"), ("QR_CODE", "ab\0cd"),
         ("EAN_13", "5901234123457"), ("DATA_MATRIX", "hello"), ("CODE_128", "AB123") })
{
    var image = reader.Write(format, text);
    var hit = reader.Read(image, new ReadOptions(Formats: new[] { format })).Single();
    Require(hit.Text == text && hit.Format == format && hit.Raw.Length > 0 && hit.Corners.Count > 0);
}

var qr = reader.Write("QR_CODE", "abc");
var pitch = qr.Width + 5;
var padded = new byte[pitch * qr.Height - 5];
for (int i = 0; i < qr.Height; i++)
    Array.Copy(qr.Pixels, i * qr.Width, padded, i * pitch, qr.Width);
Require(reader.Read(padded, qr.Width, qr.Height, new ReadOptions(FindAll: true), pitch).Single().Text == "abc");
Require(reader.Read(qr, new ReadOptions(ReadMode.Quick, Formats: new[] { "EAN_13" })).Count == 0);
Require(reader.Read(new byte[10000], 100, 100).Count == 0);
Reject<ArgumentException>(() => reader.Read(padded, qr.Width, qr.Height, stride: pitch + 1));
Reject<ArgumentException>(() => reader.Write("QR_CODE\0", "hi"));
Reject<ArgumentException>(() => reader.Write("EAN_13", "xyz"));
Reject<ArgumentException>(() => reader.Read(qr, new ReadOptions(TimeoutMs: -1)));
Parallel.For(0, 8, i => Require(reader.Read(qr).Single().Text == "abc"));
// On Alpine .NET can also load the glibc build, which lacks symbols there and
// fails only when one is called. Make sure that the musl build was chosen.
if (File.Exists("/lib/ld-musl-x86_64.so.1"))
    Require(File.ReadAllText("/proc/self/maps").Contains("/linux-musl-x64/"));
reader.Dispose();
Reject<ObjectDisposedException>(() => reader.Read(qr));
Console.WriteLine("NuGet consumer passed");
