# Android

Barleader runs on Android 7.0 (API 24) and later as it is, and on Android 5.0 and 6.0 (API 21 to
23) in an app that turns on core library desugaring:

```kotlin
android {
    compileOptions { isCoreLibraryDesugaringEnabled = true }
}
dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
}
```

Below API 24 Android has no `java.util.stream` and no `java.util.function`, which the reader uses
throughout; desugaring brings both.

## What an app uses

- Reading: `BarcodeReader.read(byte[] luminance, int width, int height, ReadOptions)` and the
  variant with `offset` and `rowStride`, such as the Y plane of a camera frame, in every mode, with
  `findAll` and with `BarcodeReader.parallel()` or an executor.
- Writing: `BarcodeWriter.encode` and the modules of the `Barcode` it returns, `isDark(x, y)`,
  `width()`, `height()` and the quiet zones, drawn by the app, for example into a `Bitmap`.

The `BufferedImage` overloads, `toImage`, `toSvg`, `toPdf` and `draw` go through `java.awt`, which
Android does not have, the SVG and the PDF too, as their shapes are `java.awt.geom` paths. The jar
carries R8 and ProGuard rules (`META-INF/proguard/barleader.pro`) that leave out the warnings about
`java.awt` and `javax.imageio`; R8 drops those methods from an app that does not call them.

## How it is checked

- `scripts/android-api-check.sh <jar>` turns the jar into dex code with D8 for API 24, as an app
  build does, and compares every class, method and field of the Java library that is left with the
  `api-versions.xml` of the newest Android platform: it fails on anything Android adds after API 24.
  With `ANDROID_MIN_API=21` it checks API 21 with core library desugaring, where what
  `desugar_jdk_libs` provides counts as present. CI runs both on every push, with the Android SDK of
  the GitHub runner. The command line (package `cli`) only runs on a desktop JVM and is not checked.
- The tests run on a desktop JVM. The same writes and reads ran on emulators of API 21 and 23 with
  desugaring and of API 24, 26, 29, 33, 34, 35 and 36, in debug and minified builds, with the same
  results as on the JVM; the changelog has the details.

## What the library does not use, and why

Java 17 has much that Android has later or not at all, and the compiler does not tell. The library
uses none of these. Each was in the code once, and the emulators or the check found it:

| Java API | On Android | Instead |
| --- | --- | --- |
| `VarHandle`, `MethodHandles.byteArrayViewVarHandle` | from API 33; a call compiles to `invoke-polymorphic`, which Android runs from API 26, and below that D8 makes the call throw | `ByteBuffer.wrap(bytes).order(...).getLong(i)` and `putLong`, which HotSpot runs as fast (`Geometry.rotateOrthogonal` turns a frame 8 bytes at a time) |
| `CharSequence.isEmpty()`, `StringBuilder.isEmpty()` | from API 35 | `length() == 0` |
| `String.chars()`, `CharSequence.chars()` | from API 24, and desugaring does not bring it | a loop over `charAt` |
| `Exception(String, Throwable, boolean, boolean)` | from API 24, and desugaring does not bring it | `fillInStackTrace()` overridden to leave the trace out (`ReedSolomonException`) |
| `ByteArrayOutputStream.writeBytes(byte[])` | from API 33 | `write(bytes, 0, bytes.length)` |
| `Collection.toArray(IntFunction)` | from API 33 | `toArray(new T[0])` |
| `AtomicReferenceArray.compareAndExchange` | from API 33 | `compareAndSet`, then `get` |
| `Stream.toList()` | from API 34 | `collect(Collectors.toList())` |
| `String.formatted` | from API 34 | `String.format` |
| `java.time` | from API 26 | the GS1 dates are checked by hand (`Gs1.dateTime`), against the strict `java.time` patterns in `Gs1DateTimeTest` |

What D8 rewrites for older devices is fine and the check does not report it: records, lambdas,
switch expressions, string concatenation, and the methods it backports, such as `List.of`,
`List.copyOf`, `Set.of`, `String.isBlank`, `String.repeat` and `ThreadLocal.withInitial`. A JDK
class Android lacks altogether, such as `java.lang.foreign`, is reported as not on Android.
