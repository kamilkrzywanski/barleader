#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
j=${GRAALVM_HOME:-${JAVA_HOME:?Set GRAALVM_HOME or JAVA_HOME}}/bin
native="$j/native-image"
case "$(uname -s)" in
    Linux) ext=so ;;
    Darwin) ext=dylib ;;
    MINGW*|MSYS*) ext=dll; native="$j/native-image.cmd" ;;
    *) echo "Unsupported platform" >&2; exit 1 ;;
esac
d=target/native
mkdir -p "$d"
classes=$(mktemp -d "$d/classes.XXXXXX")
trap 'rm -rf "$classes"' EXIT
find src/main/java -name '*.java' ! -name module-info.java > "$d/sources"
"$j/javac" --release 17 -d "$classes" @"$d/sources"
"$j/javac" -cp "$classes" -d "$classes" native/src/NativeBarcode.java
# Keep the application's ECI tables and their charsets in the image. Without
# these tables, an ECI payload can be silently decoded as Latin-1.
pkg=io.github.kamilkrzywanski.barleader
tables="$pkg.decode.TextDecoder,$pkg.encode.Eci,$pkg.encode.EciEncoderSet,$pkg.qr.QrEncoder"
"$native" --shared --no-fallback -march=compatibility --initialize-at-build-time="$tables" \
    --parallelism="${CPU_COUNT:-4}" -J-Xmx4g -R:MaxHeapSize=512m \
    -cp "$classes" -o "$d/blengine"

# Keep the runtime beside the public library, independent of the working directory.
flags=(-std=c11 -Wall -Wextra -Inative/include -I"$d")
case "$ext" in
    so)
        cc "${flags[@]}" -fPIC -fvisibility=hidden -shared native/src/barleader.c \
            -L"$d" -l:blengine.so -Wl,-z,defs,-rpath,'$ORIGIN' -o "$d/libbarleader.so"
        ;;
    dylib)
        install_name_tool -id @loader_path/blengine.dylib "$d/blengine.dylib"
        codesign --force --sign - "$d/blengine.dylib"
        cc "${flags[@]}" -fvisibility=hidden -dynamiclib native/src/barleader.c \
            "$d/blengine.dylib" -install_name @rpath/libbarleader.dylib -o "$d/libbarleader.dylib"
        ;;
    dll)
        clang "${flags[@]}" -shared native/src/barleader.c "$d/blengine.lib" \
            -Wl,/implib:"$d/barleader.lib" -o "$d/libbarleader.dll"
        ;;
esac
mkdir -p "$d/sdk"
cp "$d/libbarleader.$ext" "$d/blengine.$ext" native/include/barleader.h native/tests/roundtrip.c \
    native/USAGE.md LICENSE NOTICE "$d/sdk/"
cp "$j/../lib/svm/LICENSE_NATIVEIMAGE.txt" "$d/sdk/"
if [[ "$ext" == dll ]]; then cp "$d/barleader.lib" "$d/sdk/"; fi
