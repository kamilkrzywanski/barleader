# Android

Barleader runs on Android 7.0 (API 24) and later as it is, and on Android 4.2 to 6.0 (API 17 to 23)
in an app that turns on core library desugaring:

```kotlin
android {
    compileOptions { isCoreLibraryDesugaringEnabled = true }
}
dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
}
```

Below API 24 Android has no `java.util.stream` and no `java.util.function`, which the reader uses
throughout; desugaring brings both. An app with a minSdk below 21 may also need `multiDexEnabled`, as
any app does there that has more methods than one dex file holds.

On Android 4.2 the writers do not reliably reject text that is not valid Unicode, such as half of a
surrogate pair: its character encoders replace it, and the symbol holds the replacement.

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
  With `ANDROID_MIN_API=17` it checks API 17 with core library desugaring, where what
  `desugar_jdk_libs` provides counts as present. CI runs both on every push, with the Android SDK of
  the GitHub runner. The command line (package `cli`) only runs on a desktop JVM and is not checked.
- The tests run on a desktop JVM. The same writes and reads ran on emulators of API 21 and 23 with
  desugaring and of API 24, 26, 29, 33, 34, 35 and 36, in debug and minified builds, with the same
  results as on the JVM; the changelog has the details.
- An emulator of API 17 (Android 4.2.2) ran a smaller set with desugaring, not minified and started
  with `dalvikvm`: one symbol of each of the 28 `BarcodeType`s, read clean and turned, inverted and
  at low contrast, in seven settings, and three photos. It wrote the same modules and gave the same
  texts and orientations as the JVM, and read nothing where the JVM read nothing. API 18 to 20 are
  only covered by the check above.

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
| `Character.isSurrogate` | public from API 19 | a comparison with `MIN_SURROGATE` and `MAX_SURROGATE` |
| `java.time` | from API 26 | the GS1 dates are checked by hand (`Gs1.dateTime`), against the strict `java.time` patterns in `Gs1DateTimeTest` |

What D8 rewrites for older devices is fine and the check does not report it: records, lambdas,
switch expressions, string concatenation, and the methods it backports, such as `List.of`,
`List.copyOf`, `Set.of`, `String.isBlank`, `String.repeat` and `ThreadLocal.withInitial`. A JDK
class Android lacks altogether, such as `java.lang.foreign`, is reported as not on Android.
