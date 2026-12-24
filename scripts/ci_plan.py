# SPDX-License-Identifier: Apache-2.0
"""Select the package checks for release.yml. Only a tag can publish."""
import os
import subprocess


READER = {"linux", "wasm"}
ALL = {"native", "wasm", "nodejs", "dotnet", "assemble"}


def pull_request(paths):
    builds = set()
    for path in paths:
        if (path.startswith(("src/main/", "src/test/resources/", ".mvn/"))
                or path in {"pom.xml", "LICENSE", "NOTICE"}):
            builds.update(READER)
        elif path.startswith("bindings/wasm/") or path in {
            ".github/workflows/build-wasm.yml", ".github/workflows/pages.yml"
        }:
            builds.add("wasm")
        elif path.startswith("bindings/python/"):
            builds.add("native")
            if path == "bindings/python/tests/test_eci.py":
                builds.add("wasm")  # The browser tests share these vectors.
        elif path.startswith("bindings/nodejs/") or path == ".github/workflows/build-nodejs.yml":
            builds.add("nodejs")
        elif path.startswith("bindings/dotnet/") or path == ".github/workflows/build-dotnet.yml":
            builds.add("dotnet")
        elif path.startswith(("native/", "bindings/")) or path == ".github/workflows/build-native.yml":
            builds.update(("native", "nodejs", "dotnet"))
        elif path.startswith(("scripts/release-", "scripts/ci_plan", "scripts/test_ci_plan",
                              ".github/workflows/")):
            return ALL

    # Both packages consume the SDK archives for all five platforms.
    if builds.intersection(("nodejs", "dotnet")):
        builds.add("native")
    if "native" in builds:
        builds.discard("linux")
    return builds


def plan(event):
    if event == "workflow_dispatch" and os.environ.get("READER_ONLY") == "true":
        return READER
    if event == "pull_request":
        # Use the entire merge diff, including both sides of moves between packages.
        files = subprocess.check_output([
            "git", "diff", "--no-renames", "--name-only", "-z", os.environ["BASE_SHA"], "HEAD", "--"
        ])
        return pull_request(os.fsdecode(files).split("\0"))
    if event == "schedule":
        # A failed or cancelled run must not suppress the next attempt.
        count = subprocess.check_output([
            "gh", "api", "-X", "GET",
            f"repos/{os.environ['GITHUB_REPOSITORY']}/actions/workflows/release.yml/runs",
            "-f", "event=schedule", "-f", "status=success", "-f", "branch=master",
            "-f", "head_sha=" + os.environ["GITHUB_SHA"], "-F", "per_page=1", "--jq", ".total_count"
        ])
        if int(count) > 0:
            return set()
    return ALL


def outputs(selected):
    native = "linux" if "linux" in selected else "none"
    yield "native=" + ("all" if "native" in selected else native)
    for job in ("wasm", "nodejs", "dotnet", "assemble"):
        yield f"{job}={str(job in selected).lower()}"


if __name__ == "__main__":
    for line in outputs(plan(os.environ["GITHUB_EVENT_NAME"])):
        print(line)
