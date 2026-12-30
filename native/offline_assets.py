"""Attach verified offline components to an unsigned universal APK before zipalign and signing."""
import hashlib
import json
from pathlib import Path
import shutil
import sys
from zipfile import ZipFile, ZipInfo, ZIP_STORED

ASSETS = Path(__file__).resolve().parents[1] / "app/src/main/assets"
CODEX = json.loads((ASSETS / "codex-goals.json").read_text(encoding="utf-8"))["packs"]["arm64-v8a"]
PREFIX = "assets/offline/"
# Hash the distributed archives, in addition to the Android runtime checks on
# their contents, ABIs, versions and (for CPython) APK signing identity.
PACKS = {
    CODEX["asset"]: CODEX["sha256"],
    "python-3.13.16-3-arm64-v8a.apk": "dd4e2fab57261b2b2069c6249ff0369b4aaa3cbb7a95d50dd24c571580349c63",
    "python-3.13.16-3-x86_64.apk": "49c775b63b6e624e77cb47f15f5505b291b4d7cf2cf030664fcb35b1f52c925f",
    "vosk-model-small-cn-0.22.zip": "3af8b0e7e0f835ae9d414ce5df580237a3cfb08d586c9fbbb0f7ff29ad5b14ba",
    "vosk-0.3.75-arm64-v8a.zip": "842368b784b3f6d3e865f66b93a724f8418a29e3169a8aa453f144fae868378e",
    "vosk-0.3.75-armeabi-v7a.zip": "9ccf01f6cf63de86e0d4baab153520fcc0d3fd07725e6cb3d8ea8dd07e937901",
    "vosk-0.3.75-x86.zip": "0cae8d40e7f14e972dd87e20f227b74ec95c8d3807c81f4f2214420e31e2d1a1",
    "vosk-0.3.75-x86_64.zip": "753322fbd688d94c241eba91dc9c69acb65d231f524e3cc268ac7d0d88239193",
}


def check_assets(apk, full):
    with ZipFile(apk) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError("Duplicate APK entry")
        required = {PREFIX + name for name in PACKS} if full else set()
        if required != {n for n in names if n.startswith(PREFIX)}:
            raise ValueError(f"Unexpected offline files in {apk}")
        for name in required:
            info = archive.getinfo(name)
            if info.compress_type != ZIP_STORED or info.file_size > 100_000_000:
                raise ValueError(name)
            if hashlib.sha256(archive.read(info)).hexdigest() != PACKS[name[len(PREFIX):]]:
                raise ValueError(name)


def bundle(base, folder, output):
    check_assets(base, False)
    with output.open("xb") as target, base.open("rb") as src:
        shutil.copyfileobj(src, target)
    try:
        with ZipFile(output, "a") as archive:
            for name, digest in PACKS.items():
                data = (folder / name).read_bytes()
                if hashlib.sha256(data).hexdigest() != digest:
                    raise ValueError(f"Wrong offline component: {name}")
                archive.writestr(ZipInfo(PREFIX + name), data, ZIP_STORED)
        check_assets(output, True)
    except BaseException:
        output.unlink()
        raise


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit("Usage: offline_assets.py unsigned.apk components/ full-unsigned.apk")
    bundle(*(Path(arg) for arg in sys.argv[1:]))
