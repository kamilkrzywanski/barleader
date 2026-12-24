#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Verify each registry's exact subset against the manifest pinned by the parent run.
set -euo pipefail
[[ "$TAG" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ && "$DIGEST" =~ ^[0-9a-f]{64}$ ]]
version=${TAG#v}
case "$1" in
  npm) pattern="barleader-$version.tgz"; count=1 ;;
  npm-wasm) pattern="barleader-wasm-$version.tgz"; count=1 ;;
  nuget) pattern="Barleader.$version.nupkg"; count=1 ;;
  pypi) pattern="barleader-$version-py3-none-*.whl"; count=5 ;;
  *) exit 1 ;;
esac
mkdir dist
if [[ $# == 2 ]]; then
  # The rehearsal uses the assembled directory instead of a public release.
  cp "$2/SHA256SUMS.txt" .
  cp "$2"/$pattern dist/
else
  gh release view "$TAG" -R "$GITHUB_REPOSITORY" --json isDraft --jq '.isDraft' | grep -x false
  gh release download "$TAG" -R "$GITHUB_REPOSITORY" -p SHA256SUMS.txt
  gh release download "$TAG" -R "$GITHUB_REPOSITORY" -p "$pattern" -D dist
fi
echo "$DIGEST  SHA256SUMS.txt" | sha256sum -c -
cd dist
shopt -s nullglob
files=($pattern)
[[ ${#files[@]} == "$count" ]]
for file in "${files[@]}"; do
  sha256sum "$file" | grep -Fxf ../SHA256SUMS.txt
done
