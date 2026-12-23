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
d=target/python
mkdir -p "$d"
classes=$(mktemp -d "$d/classes.XXXXXX")
trap 'rm -rf "$classes"' EXIT
find src/main/java -name '*.java' ! -name module-info.java > "$d/sources"
"$j/javac" --release 17 -d "$classes" @"$d/sources"
"$j/javac" -cp "$classes" -d "$classes" python/native/PythonReader.java
"$native" --shared --no-fallback -march=compatibility -H:+AddAllCharsets \
    --parallelism="${CPU_COUNT:-4}" -J-Xmx4g -R:MaxHeapSize=512m \
    -cp "$classes" -o "$d/libbarleader"
cp "$d/libbarleader.$ext" python/src/barleader/
cp LICENSE NOTICE python/
