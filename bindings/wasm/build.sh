#!/usr/bin/env bash
# Builds the package's dist folder. Needs JDK 17+, Maven and Node.js.
set -euo pipefail
cd "$(dirname "$0")"
mvn -B -q "$@" clean process-classes
node pack.mjs
