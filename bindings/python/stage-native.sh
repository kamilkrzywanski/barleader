#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
for ext in so dylib dll; do
    if [[ -f target/native/sdk/libbarleader.$ext ]]; then
        cp target/native/sdk/{libbarleader,blengine}."$ext" bindings/python/src/barleader/
        cp LICENSE NOTICE target/native/sdk/LICENSE_NATIVEIMAGE.txt bindings/python/
        exit 0
    fi
done
echo 'Build the native SDK first' >&2
exit 1
