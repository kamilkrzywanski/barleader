#!/usr/bin/env bash
# Package the installed wheel and Pillow, including the native library.
set -euo pipefail
cd "$(dirname "$0")/../.."
dest=target/python/cli
mkdir -p "$dest" target/dist
python -m PyInstaller --clean --noconfirm --onefile --name barleader \
  --distpath "$dest" --workpath target/python/freeze --specpath target/python \
  --collect-binaries barleader --exclude-module numpy bindings/python/src/barleader/cli.py
exe=barleader
if [[ -f "$dest/barleader.exe" ]]; then exe=barleader.exe; fi
"$dest/$exe" src/test/resources/official/qrcode-1/13.png > "$dest/smoke.json"
python bindings/python/tests/test_images.py "$dest/$exe"
python - <<'PY'
import json
from importlib.metadata import distribution
import platform
from pathlib import Path
import sys
import sysconfig
import zipfile

dest = Path("target/python/cli")
hits = json.loads((dest / "smoke.json").read_text())
expected = Path("src/test/resources/official/qrcode-1/13.txt").read_text().strip()
assert hits[0]["text"] == expected, hits
exe = "barleader.exe" if sys.platform == "win32" else "barleader"
arch = platform.machine().lower().replace("amd64", "x86_64").replace("aarch64", "arm64")
name = f"barleader-{platform.system().lower()}-{arch}.zip"
with zipfile.ZipFile(Path("target/dist") / name, "w") as archive:
    archive.write(dest / exe, exe)
    for path in ["LICENSE", "NOTICE", "bindings/python/README.md"]:
        archive.write(path, Path(path).name)
    archive.write("bindings/python/LICENSE_NATIVEIMAGE.txt", "licenses/LICENSE_NATIVEIMAGE.txt")
    license_file = Path(sysconfig.get_path("stdlib")) / "LICENSE.txt"
    if license_file.exists():
        archive.write(license_file, "licenses/Python.txt")
    for package in ("Pillow", "PyInstaller"):
        for file in distribution(package).files or ():
            if "licenses" in file.parts or file.name.upper().startswith("LICENSE"):
                archive.write(file.locate(), f"licenses/{package}/{file.name}")
PY
