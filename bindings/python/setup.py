# SPDX-License-Identifier: Apache-2.0
import os
import platform
import sys
from pathlib import Path
from xml.etree import ElementTree

from setuptools import Distribution, setup
from setuptools.command.bdist_wheel import bdist_wheel


class BinaryDistribution(Distribution):
    def has_ext_modules(self):
        return True


class PlatformWheel(bdist_wheel):
    # ctypes uses the platform ABI, independent of the Python minor version.
    def finalize_options(self):
        super().finalize_options()
        self.root_is_pure = False

    def get_tag(self):
        tag = super().get_tag()[2]
        if sys.platform == "darwin" and tag.endswith("_universal2"):
            # A universal2 Python can load a thin dylib for its current architecture.
            # Native Image compiles only that slice, so the wheel must be thin too.
            tag = tag.removesuffix("_universal2") + "_" + platform.machine()
        return "py3", "none", tag


ext = {"linux": "so", "darwin": "dylib", "win32": "dll"}[sys.platform]
library = "libbarleader." + ext
if not (Path("src/barleader") / library).is_file():
    raise RuntimeError("Run bindings/python/build-native.sh from the repository root first")
version = ElementTree.parse("../../pom.xml").findtext("{*}version").replace("-SNAPSHOT", ".dev0")
setup(distclass=BinaryDistribution, version=os.environ.get("BARLEADER_VERSION", version),
      package_data={"barleader": [library, "blengine." + ext]}, cmdclass={"bdist_wheel": PlatformWheel})
