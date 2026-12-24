#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Exercise the download path without a registry, credentials or GitHub writes.
set -euo pipefail
script=$(realpath "$(dirname "$0")/release-download.sh")
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cd "$tmp"
export TAG=v1.2.3
mkdir assets
echo npm > assets/barleader-1.2.3.tgz
echo wasm > assets/barleader-wasm-1.2.3.tgz
echo nuget > assets/Barleader.1.2.3.nupkg
for os in a b c d e; do
  echo "$os" > "assets/barleader-1.2.3-py3-none-$os.whl"
done
sha256sum assets/* | sed 's@  assets/@  @' > assets/SHA256SUMS.txt
DIGEST=$(sha256sum assets/SHA256SUMS.txt | cut -d' ' -f1)
export DIGEST
verify() {
  rm -rf dist
  bash "$script" "$1" assets
}
reject() {
  if verify "$1" >/dev/null 2>&1; then
    echo "Unexpected acceptance for $1" >&2
    exit 1
  fi
}
for registry in npm npm-wasm nuget pypi; do verify "$registry"; done
# The names share a prefix. Each publisher must get its own package only.
verify npm
[[ $(ls dist) == barleader-1.2.3.tgz ]]
verify npm-wasm
[[ $(ls dist) == barleader-wasm-1.2.3.tgz ]]
TAG=v1.2.4 reject npm
TAG=v1.2.4 reject npm-wasm
TAG=master reject nuget
rm assets/*-e.whl
reject pypi
echo corrupted >> assets/barleader-1.2.3.tgz
reject npm
echo corrupted >> assets/barleader-wasm-1.2.3.tgz
reject npm-wasm
echo extra >> assets/SHA256SUMS.txt
reject nuget
