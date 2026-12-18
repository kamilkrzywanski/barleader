#!/usr/bin/env bash
# Checks that the library uses nothing of the Java library that Android lacks at its minimum API
# level, 24 unless ANDROID_MIN_API says otherwise. See docs/ANDROID.md.
#
#   scripts/android-api-check.sh target/barleader-<version>.jar
#   ANDROID_MIN_API=21 scripts/android-api-check.sh target/barleader-<version>.jar
#
# Below 24 it checks an app with core library desugaring: what desugar_jdk_libs provides counts as
# present. The list of that comes from desugar_jdk_libs_configuration, downloaded once from Google's
# Maven repository into ~/.cache/barleader/android and checked against its SHA-256.
#
# It needs an Android SDK with build-tools and a platform (ANDROID_HOME, as the GitHub runners
# have it). D8 turns the jar into dex code for that level, rewriting what it can for older devices,
# and AndroidApiCheck compares what is left with the platform's api-versions.xml. The command line
# (package cli) only runs on a desktop JVM and is not checked; java.awt and javax.imageio are only
# behind the BufferedImage and Graphics2D overloads.
set -euo pipefail

jar=${1:?usage: scripts/android-api-check.sh <barleader jar>}
min=${ANDROID_MIN_API:-24}
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [ -z "$sdk" ] || [ ! -d "$sdk/build-tools" ] || [ ! -d "$sdk/platforms" ]; then
  echo "No Android SDK: set ANDROID_HOME to one with build-tools and a platform." >&2
  exit 2
fi
build_tools=$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)
# The newest released platform: android-36, android-37.2, not a beta or an extension SDK.
platform=$(ls -d "$sdk"/platforms/android-* | grep -E '/android-[0-9]+(\.[0-9]+)?$' | sort -V | tail -1)
if [ -z "$platform" ] || [ ! -f "$platform/data/api-versions.xml" ]; then
  echo "No released platform with data/api-versions.xml in $sdk/platforms." >&2
  exit 2
fi

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
desugared=()
d8_desugar=()
if [ "$min" -lt 24 ]; then
  version=2.1.5
  sha=7bc9051b3a1ec19806311dcb6aa9b9ba7ef9c22caa6f4810da55bde285fb7770
  cache=${XDG_CACHE_HOME:-$HOME/.cache}/barleader/android
  config=$cache/desugar_jdk_libs_configuration-$version.jar
  if [ ! -f "$config" ] || [ "$(sha256sum "$config" | cut -d' ' -f1)" != "$sha" ]; then
    mkdir -p "$cache"
    curl -sSfL -o "$config.part" "https://dl.google.com/dl/android/maven2/com/android/tools/desugar_jdk_libs_configuration/$version/desugar_jdk_libs_configuration-$version.jar"
    if [ "$(sha256sum "$config.part" | cut -d' ' -f1)" != "$sha" ]; then
      echo "desugar_jdk_libs_configuration-$version.jar does not have the expected SHA-256." >&2
      exit 2
    fi
    mv "$config.part" "$config"
  fi
  unzip -p "$config" META-INF/desugar/d8/lint/compile_api_level_30/desugared_apis_30_$([ "$min" -ge 21 ] && echo 21 || echo 1).txt > "$work/desugared.txt"
  unzip -p "$config" META-INF/desugar/d8/desugar.json > "$work/desugar.json"
  desugared=(--desugared "$work/desugared.txt")
  d8_desugar=(--desugared-lib "$work/desugar.json")
fi
"$build_tools/d8" --release --min-api "$min" --lib "$platform/android.jar" ${d8_desugar[@]+"${d8_desugar[@]}"} --output "$work" "$jar" 2> "$work/d8.log" || {
  cat "$work/d8.log" >&2
  exit 1
}
# D8 compiles a call it cannot run below some level, such as a VarHandle access, and only warns.
if grep -q 'only supported starting with' "$work/d8.log"; then
  grep -A1 'only supported starting with' "$work/d8.log" >&2
  echo "D8 cannot make the above run on Android API $min; see docs/ANDROID.md" >&2
  exit 1
fi
"$build_tools/dexdump" -d "$work/classes.dex" > "$work/dex.txt"
echo "Checking $(basename "$jar") against $(basename "$platform") api-versions.xml, minimum API $min${desugared:+ with core library desugaring}, D8 of $(basename "$build_tools")"
java "$(dirname "$0")/AndroidApiCheck.java" "$platform/data/api-versions.xml" "$work/dex.txt" "$min" \
  Lio/github/kamilkrzywanski/barleader/ \
  --skip Lio/github/kamilkrzywanski/barleader/cli/ \
  --allow-missing java/awt/ \
  --allow-missing javax/imageio/ \
  ${desugared[@]+"${desugared[@]}"}
