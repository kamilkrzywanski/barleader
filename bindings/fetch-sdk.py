# SPDX-License-Identifier: Apache-2.0
"""Stage the pinned public C ABI 1 libraries for a package, without rebuilding GraalVM."""
import argparse
import hashlib
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

VERSION = Path(__file__).with_name("sdk-version").read_text(encoding="ascii").strip()
BASE = f"https://github.com/kamilkrzywanski/barleader/releases/download/v{VERSION}"
# Pin the published bytes, including when a release asset is later replaced.
ARCHIVES = {
    "osx-arm64": ("darwin-arm64", "dylib", "f2a67a679af9f3c9f1cb6af78cd0b94c6dbb5f7561869739596614339c165b8e"),
    "osx-x64": ("darwin-x86_64", "dylib", "ec7d168f0cbbfd2cc3b7be45737859fcfa1c10051534a748577f57fc87162ae3"),
    "linux-arm64": ("linux-arm64", "so", "64e7b972712fc0599f18bde449b0edae70911f3fe2df39905dc535a319586e9c"),
    "linux-x64": ("linux-x86_64", "so", "108b4d48d088bd88ef8b2e430da63c8eb8ca1e06153de0192da9d6ad59bfdf74"),
    # Not in the pinned release. Release builds take it from the current run.
    "linux-musl-x64": ("linux-musl-x86_64", "so", None),
    "win-x64": ("windows-x86_64", "dll", "0c64b20b86579674a2a98c410a09d86e818f0ef63688a8e283d5c9d3383d143f"),
}


def stage(destination, target, source):
    with tempfile.TemporaryDirectory() as tmp:
        for rid, (platform, ext, digest) in ARCHIVES.items():
            if target and rid != target:
                continue
            if not source and digest is None:
                if target:
                    raise ValueError(f"{rid} is not in release {VERSION}. Use --source.")
                print(f"Skipped {rid}, not in release {VERSION}")
                continue
            name = f"barleader-native-{platform}.zip"
            # Release builds consume this run's tested SDKs, never the previous release.
            if source:
                path = source / name
            else:
                path = Path(tmp) / name
                subprocess.run(["curl", "-fsSL", "--retry", "4", "--proto", "=https",
                                "-o", str(path), f"{BASE}/{name}"], check=True)
                if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
                    raise ValueError(f"SHA-256 mismatch for {name}")
            folder = destination / rid / "native"
            folder.mkdir(parents=True, exist_ok=True)
            with zipfile.ZipFile(path) as archive:
                files = [f"libbarleader.{ext}", f"blengine.{ext}", "LICENSE_NATIVEIMAGE.txt"]
                if target:
                    files.append("barleader.h")
                    if ext == "dll":
                        files.append("barleader.lib")
                for file in files:
                    with archive.open(file) as src, (folder / file).open("wb") as dst:
                        shutil.copyfileobj(src, dst)
            print(f"Staged {rid} from {source or BASE}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("destination", type=Path)
    parser.add_argument("--target", choices=ARCHIVES, help="Stage one SDK including its development files")
    parser.add_argument("--source", type=Path, help="Directory of SDK archives from the current CI run")
    args = parser.parse_args()
    stage(args.destination, args.target, args.source)
