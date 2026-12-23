# Building Python wheels and standalone commands

The Java build remains independent. GraalVM Community JDK 21 compiles the
reader to a shared library. The Python CLI uses Pillow for image decoding
and PyInstaller to include Python, Pillow and the reader in one executable.
It has its own JSON interface, separate from the Java command line.

## Test locally

Use a fresh virtual environment with Python 3.10+ and a GraalVM installation
with Native Image and its C toolchain. From the repository root in Bash
(Git Bash on Windows), set GRAALVM_HOME, then run

```sh
bash bindings/python/build-native.sh
python -m pip wheel --no-deps ./bindings/python -w target/wheels
python -m pip install target/wheels/*.whl pillow pyinstaller
python -m unittest discover -s bindings/python/tests -v
bash bindings/python/package-cli.sh
```

Rebuild the library after changing Java. A snapshot such as 0.6.1-SNAPSHOT
becomes 0.6.1.dev0. The unsigned CLI archive in target/dist includes the
executable, license, notice and usage notes.

## Release

1. Run the Native SDK, Python and CLI workflow on the candidate branch with
   both publication switches off. Check the five artifacts. Each runner
   tests the extracted C SDK, installs its wheel, runs reader and writer tests
   and checks the executable on a QR. Each artifact includes a wheel, a CLI ZIP
   and a native SDK ZIP with the public header and shared libraries.
   The targets are Linux and macOS on x86-64 and ARM64, and Windows x64.
   Both macOS targets require macOS 15 or later for the SDK, wheel and CLI.
   Check the minimum OS versions in the build log before lowering this floor.
2. Keep the existing Java tag and release procedure. Wait until the GitHub
   release is published. This workflow must already be on the tagged commit.
3. For PyPI, configure a trusted publisher for project `barleader`, repository
   `kamilkrzywanski/barleader`, workflow `native.yml`, environment `pypi`.
   Restrict that environment to release tags and configure required reviewers.
4. Trigger from the release tag. The two switches are independent. For example,
   after v0.6.1 exists, to upload GitHub assets only, use
   `gh workflow run native.yml --ref v0.6.1 -f github_release=true`.
   To publish wheels as well, add `-f pypi=true`. No PyPI token is needed.
   For a PyPI-only run, omit the GitHub switch. Each invocation rebuilds
   from the tag. Existing assets and published PyPI versions cannot be
   replaced by this workflow. Check for partial uploads before retrying.
