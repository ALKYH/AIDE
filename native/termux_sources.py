"""Build the source companion for a release containing libaidebash.so."""
import hashlib
from pathlib import Path
import re
import shutil
import sys
import tarfile
from urllib.request import urlopen
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parent.parent
COMMIT = "1e6ed3cb18671944a9fc546e1f0febb84a0a848f"
PACKAGES_HASH = "bd551472a83a815640b14a1c96d77a5dd608ef24d3f4f9c7dbb09b3183d1ec6a"
VERSION = "5.3.20"
NAME = "AIDE-Termux-Bash-" + VERSION + "-sources.zip"


def fetch(folder, name, sha, url):
    path = folder / name
    if not path.exists():
        with urlopen(url, timeout=75) as response, path.open("wb") as output:
            shutil.copyfileobj(response, output)
    if hashlib.sha256(path.read_bytes()).hexdigest() != sha:
        raise ValueError("Checksum failed: " + str(path))
    return path


def build(folder):
    folder.mkdir(parents=True, exist_ok=True)
    packages = fetch(folder, "termux-packages.tar.gz", PACKAGES_HASH,
                     "https://codeload.github.com/termux/termux-packages/tar.gz/" + COMMIT)
    with tarfile.open(packages) as tar:
        recipe = tar.extractfile("termux-packages-" + COMMIT + "/packages/bash/build.sh").read().decode()
    if "TERMUX_PKG_VERSION=" + VERSION not in recipe:
        raise ValueError("Unexpected Termux Bash version")
    digest = re.search(r"TERMUX_PKG_SHA256=([0-9a-f]{64})", recipe).group(1)
    url = "https://mirrors.kernel.org/gnu/bash/"
    sources = [packages, fetch(folder, "bash-5.3.tar.gz", digest, url + "bash-5.3.tar.gz")]
    for i, patch_hash in re.findall(r"PATCH_CHECKSUMS\[(\d+)\]=([0-9a-f]{64})", recipe):
        patch = "bash53-" + i
        sources.append(fetch(folder, patch, patch_hash, url + "bash-5.3-patches/" + patch))
    if len(sources) != 22:
        raise ValueError("Unexpected number of GNU patches")
    with ZipFile(folder / NAME, "w", ZIP_DEFLATED) as archive:
        for item in sources:
            archive.write(item, item.name)
        for item in ["native/termux_runtime.py", "native/termux_sources.py",
                     "app/src/main/assets/termux-bash.json", "docs/termux-bash.md"]:
            archive.write(ROOT / item, item)
        archive.write(ROOT / "app/src/main/assets/third-party/bash/COPYING", "COPYING")
    print(folder / NAME)


if __name__ == "__main__":
    build(Path(sys.argv[1]))
