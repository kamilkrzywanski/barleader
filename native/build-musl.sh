#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Build and test the x64 SDK for Alpine in Docker. GraalVM CE itself needs
# glibc, so this uses the musl build of Liberica Native Image Kit 21.
set -euo pipefail
cd "$(dirname "$0")/.."
image=bellsoft/liberica-native-image-kit-container:jdk-21-nik-23.1.13.1-musl@sha256:da79bdcd3bf5aa068456bda485e130899a69f807cd8da5b56ac37ea2773a951e
limits=()
if [[ -n "${CPU_LIST:-}" ]]; then limits=(--cpuset-cpus "$CPU_LIST"); fi
docker run --rm "${limits[@]}" -v "$PWD:/work" -w /work -e CPU_COUNT="${CPU_COUNT:-4}" \
    -e OWNER="$(id -u):$(id -g)" --entrypoint sh "$image" -euc '
        trap "chown -R $OWNER target" EXIT
        apk add --no-cache bash python3 build-base zlib-dev
        bash native/build-library.sh
        python3 native/package-sdk.py
        bash native/test-sdk.sh target/test-sdk'
# The same files must also run on an older, unmodified Alpine.
docker run --rm "${limits[@]}" -v "$PWD:/work:ro" -w /work/target/test-sdk alpine:3.18 ./roundtrip
