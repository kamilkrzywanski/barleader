# SPDX-License-Identifier: Apache-2.0
"""Package the two libraries together and unpack a clean copy for the C test."""
from pathlib import Path
import platform
import sys
import sysconfig
import zipfile

sdk = Path("target/native/sdk")
ext = {"linux": "so", "darwin": "dylib", "win32": "dll"}[sys.platform]
arch = platform.machine().lower().replace("amd64", "x86_64").replace("aarch64", "arm64")
system = platform.system().lower()
if "musl" in (sysconfig.get_config_var("HOST_GNU_TYPE") or ""):
    system += "-musl"
name = f"barleader-native-{system}-{arch}.zip"
files = [f"libbarleader.{ext}", f"blengine.{ext}", "barleader.h", "roundtrip.c",
         "USAGE.md", "LICENSE", "NOTICE", "LICENSE_NATIVEIMAGE.txt"]
if ext == "dll":
    files.append("barleader.lib")
dist = Path("target/dist")
dist.mkdir(exist_ok=True)
with zipfile.ZipFile(dist / name, "w", zipfile.ZIP_DEFLATED) as archive:
    for file in files:
        archive.write(sdk / file, file)
with zipfile.ZipFile(dist / name) as archive:
    archive.extractall("target/test-sdk")
