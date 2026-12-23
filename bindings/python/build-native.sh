#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
bash native/build-library.sh
bash bindings/python/stage-native.sh
