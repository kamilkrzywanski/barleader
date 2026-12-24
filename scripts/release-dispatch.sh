#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
case "$1" in
  native) ref="$GITHUB_REF_NAME" ;;
  dotnet|nodejs|wasm) ref=master ;;
  *) exit 1 ;;
esac
# A separate dispatch keeps the OIDC identity of each registered publisher.
# Use the API version that returns the run ID, never guess from the most recent run.
api="repos/$GITHUB_REPOSITORY/actions"
run=$(gh api -H 'X-GitHub-Api-Version: 2026-03-10' "$api/workflows/$1.yml/dispatches" \
  -f ref="$ref" -f "inputs[tag]=$GITHUB_REF_NAME" -f "inputs[digest]=$DIGEST" --jq .workflow_run_id)
[[ "$run" =~ ^[0-9]+$ ]]
echo "[$1]($GITHUB_SERVER_URL/$GITHUB_REPOSITORY/actions/runs/$run)" >> "$GITHUB_STEP_SUMMARY"
while true; do
  sleep 15
  result=$(gh api "$api/runs/$run" --jq '.conclusion // "pending"')
  case "$result" in
    success) exit 0 ;;
    pending) continue ;;
    *) echo "$1 publication ended with $result" >&2; exit 1 ;;
  esac
done
