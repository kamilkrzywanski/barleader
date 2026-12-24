# SPDX-License-Identifier: Apache-2.0
import os
import unittest
from unittest.mock import patch

from ci_plan import outputs, plan, pull_request


class BuildSelection(unittest.TestCase):
    def test_pull_requests(self):
        for paths, expected in [
            (["README.md", "src/test/java/ExampleTest.java"], set()),
            (["src/main/java/Scan.java"], {"linux", "wasm"}),
            (["pom.xml"], {"linux", "wasm"}),
            (["src/test/resources/official/qrcode-1/13.png"], {"linux", "wasm"}),
            (["bindings/wasm/demo/worker.js"], {"wasm"}),
            (["bindings/python/tests/test_reader.py"], {"native"}),
            (["bindings/python/tests/test_eci.py"], {"native", "wasm"}),
            (["bindings/nodejs/index.js"], {"native", "nodejs"}),
            (["bindings/dotnet/src/Reader.cs"], {"native", "dotnet"}),
            (["bindings/fetch-sdk.py"], {"native", "nodejs", "dotnet"}),
            (["native/include/barleader.h"], {"native", "nodejs", "dotnet"}),
            ([".github/workflows/build-nodejs.yml", "pom.xml"], {"native", "nodejs", "wasm"}),
        ]:
            with self.subTest(paths=paths):
                self.assertEqual(pull_request(paths), expected)

    @patch.dict(os.environ, clear=True)
    @patch("ci_plan.subprocess.check_output")
    def test_move_diff_uses_merge_first_parent(self, git):
        git.return_value = b"bindings/dotnet/a file\0bindings/nodejs/a file\0"
        self.assertEqual(plan("pull_request"), {"native", "nodejs", "dotnet"})
        git.assert_called_once_with(["git", "diff", "--no-renames", "--name-only", "-z", "HEAD^1", "HEAD", "--"])

    @patch.dict(os.environ, GITHUB_REPOSITORY="owner/repo", GITHUB_SHA="revision", READER_ONLY="false")
    @patch("ci_plan.subprocess.check_output")
    def test_skip_only_successfully_rehearsed_revisions(self, gh):
        gh.return_value = b"1\n"
        self.assertEqual(plan("schedule"), set())
        args = gh.call_args.args[0]
        for arg in ("event=schedule", "branch=master", "status=success", "head_sha=revision"):
            self.assertIn(arg, args)
        gh.return_value = b"0\n"
        full = {"native", "nodejs", "dotnet", "wasm", "assemble"}
        self.assertEqual(plan("schedule"), full)
        self.assertEqual(plan("workflow_dispatch"), full)
        self.assertEqual(plan("push"), full)
        self.assertEqual(pull_request(["scripts/release-dispatch.sh"]), full)
        self.assertEqual(pull_request([".github/workflows/release.yml"]), full)

    @patch.dict(os.environ, READER_ONLY="true")
    def test_short_rehearsal_never_applies_to_a_tag(self):
        self.assertEqual(plan("workflow_dispatch"), pull_request(["src/main/java/Scan.java"]))
        self.assertIn("assemble", plan("push"))

    def test_workflow_outputs(self):
        self.assertEqual(list(outputs({"linux", "wasm"})), [
            "native=linux", "wasm=true", "nodejs=false", "dotnet=false", "assemble=false"
        ])
        self.assertIn("native=all", outputs({"native"}))
        self.assertIn("native=none", outputs(set()))


if __name__ == "__main__":
    unittest.main()
