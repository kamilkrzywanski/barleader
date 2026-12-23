// SPDX-License-Identifier: Apache-2.0
using System.Runtime.InteropServices;
using System.Text;

namespace Barleader;

public enum ReadMode { Fast, Quick, Aggressive }
public sealed record ReadOptions(ReadMode Mode = ReadMode.Fast, bool FindAll = false,
    int TimeoutMs = 0, IReadOnlyList<string>? Formats = null);
public sealed record GrayImage(byte[] Pixels, int Width, int Height);
public readonly record struct Point(double X, double Y);
public sealed record Barcode(string Format, string Text, byte[] Raw, int Orientation,
    double Confidence, IReadOnlyList<Point> Corners);

/// <summary>Reuse for multiple calls. Operations on one instance are serialized.</summary>
public sealed class BarcodeReader : IDisposable
{
    private readonly Native.Context context = new();
    private readonly object gate = new();
    private static readonly UTF8Encoding Utf8 = new(false, true);

    public void Dispose()
    {
        lock (gate) context.Dispose();
    }

    private static string Format(string value)
    {
        if (string.IsNullOrEmpty(value) || value.Any(c => !char.IsAsciiLetterOrDigit(c) && c != '_'))
            throw new ArgumentException("Expected a single format name.");
        return value;
    }

    internal static byte[] Copy(IntPtr address, int size)
    {
        var bytes = new byte[size];
        if (size != 0) Marshal.Copy(address, bytes, 0, size);
        return bytes;
    }

    public IReadOnlyList<Barcode> Read(GrayImage image, ReadOptions? options = null)
    {
        ArgumentNullException.ThrowIfNull(image);
        return Read(image.Pixels, image.Width, image.Height, options);
    }

    public IReadOnlyList<Barcode> Read(byte[] pixels, int width, int height,
        ReadOptions? options = null, int? stride = null)
    {
        ArgumentNullException.ThrowIfNull(pixels);
        options ??= new();
        var pitch = stride ?? width;
        if (width <= 0 || height <= 0 || pitch < width || (long)width * height > 32_000_000 ||
            (long)(height - 1) * pitch + width > pixels.Length)
            throw new ArgumentException("Invalid grayscale dimensions, stride or buffer size.");
        if (options.Formats is { Count: 0 }) throw new ArgumentException("Empty format filter.");
        var names = options.Formats is null ? "" : string.Join(",", options.Formats.Select(Format));
        var hits = new List<Barcode>();
        Exception? error = null;

        // Native memory lasts only until callback return. Never unwind through the C ABI.
        void Accept(IntPtr user, IntPtr format, IntPtr text, int length, IntPtr raw, int size,
                    int angle, double score, IntPtr xy, int count)
        {
            try
            {
                var coords = new double[2 * count];
                if (count > 0) Marshal.Copy(xy, coords, 0, coords.Length);
                var points = new Point[count];
                for (int i = 0; i < count; i++) points[i] = new(coords[2 * i], coords[2 * i + 1]);
                hits.Add(new(Marshal.PtrToStringUTF8(format)!, Marshal.PtrToStringUTF8(text, length)!,
                             Copy(raw, size), angle, score, points));
            }
            catch (Exception ex) { error = ex; }
        }

        lock (gate)
        {
            Native.Check(Native.bl_v1_read(context, pixels, pixels.Length, width, height, pitch,
                (int)options.Mode, options.FindAll ? 1 : 0, options.TimeoutMs, names, Accept, IntPtr.Zero));
        }
        if (error != null) throw new InvalidOperationException("Could not copy barcode.", error);
        return hits;
    }

    public GrayImage Write(string format, string text, int scale = 4)
    {
        var data = Utf8.GetBytes(text);
        GrayImage? image = null;
        Exception? error = null;
        void Accept(IntPtr user, IntPtr pixels, int width, int height)
        {
            try { image = new(Copy(pixels, checked(width * height)), width, height); }
            catch (Exception ex) { error = ex; }
        }
        lock (gate)
        {
            Native.Check(Native.bl_v1_write(context, Format(format), data, data.Length, scale, Accept, IntPtr.Zero));
        }
        return image ?? throw new InvalidOperationException("Could not copy image.", error);
    }
}
