"""Assemble only the requested ABI. No dependency on the host Python ABI."""
import hashlib
import os
from pathlib import Path
import platform
import subprocess
import sys
import urllib.request
from zipfile import ZipFile

sdk, abi = sys.argv[1:]
target = {"arm64-v8a": "aarch64", "x86_64": "x86_64"}[abi]
base = Path("build")
root = base / "generated" / abi
libs = root / "jni" / abi
assets = root / "assets"
cache = base / "downloads"
for folder in (libs, assets, cache):
    folder.mkdir(parents=True, exist_ok=True)


def fetch(url, digest):
    path = cache / url.split("/")[-1]
    if not path.exists():
        with urllib.request.urlopen(url, timeout=90) as response:
            data = response.read()
        if hashlib.sha256(data).hexdigest() != digest:
            raise ValueError(url)
        path.write_bytes(data)
    if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
        raise ValueError(f"Bad SHA-256: {path}")
    return ZipFile(path)


def archive(flavor):
    sha = {
        "arm64-v8a": "fae8cfd4d3910b6f978b22279fe820c0c6ba49d0ea20f7b106aa6130f1c8f355",
        "x86_64": "77a6a3325aff0a171c36c11c8c3b2204a53783a3d42c29cff10a5ddecee5bfb6",
        "stdlib": "68e3f71e6e2f2a2febb22f2d3575657787b3dd94f07d2c6f3780461babbcbf58",
    }
    return fetch("https://repo.maven.apache.org/maven2/com/chaquo/python/target/"
                 f"3.13.16-0/target-3.13.16-0-{flavor}.zip", sha[flavor])


vfs = fetch("https://files.pythonhosted.org/packages/b2/9e/429d92eeb61de5c726fd3a522b28553cd69139fa63ed789eaaa29e006c90/pyfakefs-6.3.2-py3-none-any.whl",
            "20b9889981459dde1fe1548b0e6c298a72c373951f9bd81a3c397ddda8591c55")
# CPython zipimport reads the installed, immutable APK, including compressed sources.
for lib in (archive("stdlib"), vfs):
    for name in lib.namelist():
        if not name.startswith("pyfakefs/tests/"):
            lib.extract(name, assets / "py")

inc = base / "headers" / abi
modules = []
with archive(abi) as dist:
    for name in dist.namelist():
        file = Path(name).name
        if name.startswith("include/"):
            dist.extract(name, inc)
        elif name.startswith("jniLibs/") and file.endswith(".so"):
            (libs / file).write_bytes(dist.read(name))
        elif name.startswith("lib-dynload/") and file.endswith(".so"):
            module = file.split(".")[0]
            if module.startswith(("xx", "_xx")):
                continue
            modules.append(module)
            (libs / f"libpyext_{module}.so").write_bytes(dist.read(name))
(assets / "extensions.txt").write_text(" ".join(sorted(modules)), encoding="ascii")

host = {"Windows": "windows", "Darwin": "darwin", "Linux": "linux"}[platform.system()]
ndk = Path(os.environ.get("ANDROID_NDK_HOME") or Path(sdk) / "ndk/28.2.13676358")
clang = ndk / f"toolchains/llvm/prebuilt/{host}-x86_64/bin/clang"
subprocess.run([str(clang) + (".exe" if host == "windows" else ""),
                f"--target={target}-linux-android29", "-shared", "-fPIC", "-O2", "-Wall",
                "-Werror", "-Wl,-z,max-page-size=16384", "-Wl,--no-undefined",
                "-I", inc / "include/python3.13", "bridge.c", "-L", libs,
                "-lpython3.13", "-lpyext_zlib", "-llog", "-o", libs / "libaidepython.so"], check=True)
