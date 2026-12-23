// SPDX-License-Identifier: Apache-2.0
using System.Runtime.InteropServices;

[assembly: DefaultDllImportSearchPaths(DllImportSearchPath.AssemblyDirectory |
    DllImportSearchPath.SafeDirectories | DllImportSearchPath.UseDllDirectoryForDependencies)]

namespace Barleader;

internal static class Native
{
    private const string Library = "libbarleader";

    [UnmanagedFunctionPointer(CallingConvention.Cdecl)]
    internal delegate void Hit(IntPtr user, IntPtr format, IntPtr text, int length, IntPtr raw,
        int size, int orientation, double confidence, IntPtr xy, int points);

    [UnmanagedFunctionPointer(CallingConvention.Cdecl)]
    internal delegate void Image(IntPtr user, IntPtr pixels, int width, int height);

    [DllImport(Library, CallingConvention = CallingConvention.Cdecl)]
    internal static extern int bl_abi_version();

    [DllImport(Library, CallingConvention = CallingConvention.Cdecl)]
    internal static extern int bl_v1_create(out IntPtr handle);

    [DllImport(Library, CallingConvention = CallingConvention.Cdecl)]
    internal static extern int bl_v1_destroy(IntPtr handle);

    [DllImport(Library, CallingConvention = CallingConvention.Cdecl)]
    internal static extern int bl_v1_read(Context context, byte[] pixels, int size, int width, int height,
        int stride, int mode, int all, int timeout, [MarshalAs(UnmanagedType.LPUTF8Str)] string formats,
        Hit callback, IntPtr user);

    [DllImport(Library, CallingConvention = CallingConvention.Cdecl)]
    internal static extern int bl_v1_write(Context context, [MarshalAs(UnmanagedType.LPUTF8Str)] string format,
        byte[] text, int size, int scale, Image callback, IntPtr user);

    internal static void Check(int status)
    {
        if (status == -1) throw new ArgumentException("Invalid input, format or options.");
        if (status == -2) throw new ArgumentException("Rendered image exceeds 32 megapixels.");
        if (status < 0) throw new InvalidOperationException($"Native barcode operation failed ({status}).");
    }

    internal sealed class Context : SafeHandle
    {
        internal Context() : base(IntPtr.Zero, true)
        {
            if (bl_abi_version() != 1) throw new NotSupportedException("Barleader requires ABI 1.");
            Check(bl_v1_create(out var ptr));
            SetHandle(ptr);
        }

        public override bool IsInvalid => handle == IntPtr.Zero;
        protected override bool ReleaseHandle() => bl_v1_destroy(handle) == 0;
    }
}
