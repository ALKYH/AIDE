"""Install the unmodified Termux Bash executable as an APK-managed entry point.

Android 10+ apps cannot execve programs from app-private writable storage.
The shared libraries are deployed on demand, separately from this entry point.
"""
import hashlib
import json
import os
from pathlib import Path
import shutil
import sys
import tempfile
from urllib.parse import quote
from urllib.request import urlopen
import zipfile

ROOT = Path(__file__).resolve().parent.parent
CATALOG = ROOT / "app/src/main/assets/termux-bash.json"
CACHE = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "aide-termux"


def matches(file, spec):
    if not file.is_file() or file.stat().st_size != spec["size"]:
        return False
    return hashlib.sha256(file.read_bytes()).hexdigest() == spec["sha256"]


def archive(tag, pack):
    CACHE.mkdir(exist_ok=True, parents=True)
    cached = CACHE / (pack["sha256"] + ".zip")
    if matches(cached, pack):
        return cached
    url = "https://github.com/termux/termux-packages/releases/download/{}/{}".format(
        quote(tag, safe=""), pack["asset"])
    with tempfile.TemporaryDirectory(dir=CACHE) as staging:
        temp = Path(staging) / "archive.zip"
        with urlopen(url, timeout=90) as response, temp.open("wb") as out:
            while chunk := response.read(65536):
                if out.tell() + len(chunk) > pack["size"]:
                    raise ValueError("Oversized Termux bootstrap")
                out.write(chunk)
        if not matches(temp, pack):
            raise ValueError("Termux bootstrap digest mismatch: " + url)
        temp.replace(cached)
    return cached


def main(destination):
    catalog = json.loads(CATALOG.read_text(encoding="utf-8"))
    for abi, pack in catalog["packs"].items():
        binary = destination / abi / "libaidebash.so"
        if matches(binary, pack["bash"]):
            continue
        binary.parent.mkdir(exist_ok=True, parents=True)
        with zipfile.ZipFile(archive(catalog["tag"], pack)) as z:
            with z.open("bin/bash") as source, binary.open("wb") as out:
                shutil.copyfileobj(source, out)
        if not matches(binary, pack["bash"]):
            raise ValueError("Termux Bash digest mismatch: " + abi)
        binary.chmod(0o755)


if __name__ == "__main__":
    main(Path(sys.argv[1]))
