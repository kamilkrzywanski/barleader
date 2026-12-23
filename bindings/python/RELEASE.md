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

Follow the [shared release procedure](../../RELEASE.md). The native matrix
tests the extracted C SDK, installs its wheel, runs reader and writer tests
and checks the executable on a QR. The targets are Linux and macOS on x86-64
and ARM64, and Windows x64. Both macOS targets require macOS 15 or later.
The PyPI publisher downloads the five tested wheels from GitHub Release.
