#!/usr/bin/env bash
set -euo pipefail
cd "$1"
if [[ -f barleader.lib ]]; then
    clang -std=c11 roundtrip.c barleader.lib -o roundtrip.exe
    ./roundtrip.exe
else
    cc -std=c11 -Wall -Wextra roundtrip.c -L. -lbarleader -Wl,-rpath,"$PWD" -o roundtrip
    ./roundtrip
fi
