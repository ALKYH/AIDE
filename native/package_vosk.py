"""Create AIDE offline speech engine archives from the pinned Maven AAR."""
import argparse
import hashlib
from pathlib import Path
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

VERSION = "0.3.75"
SHA256 = "ab2f8b91ac8051561aa325546b35fed9a68b36b8121bac5c6fb927525c4adfad"


def package(aar, dest):
    if hashlib.sha256(aar.read_bytes()).hexdigest() != SHA256:
        raise ValueError("Expected the official vosk-android 0.3.75 AAR")
    dest.mkdir(parents=True, exist_ok=True)
    with ZipFile(aar) as source:
        for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
            name = f"jni/{abi}/libvosk.so"
            data = source.read(name)
            target = dest / f"vosk-{VERSION}-{abi}.zip"
            with ZipFile(target, "w") as archive:
                archive.writestr(ZipInfo(name), data, ZIP_DEFLATED, 9)
                archive.writestr(ZipInfo("LICENSE"), (Path(__file__).resolve().parents[1] / "LICENSE").read_bytes(), ZIP_DEFLATED)
                archive.writestr(ZipInfo("NOTICE"), f"Vosk Android {VERSION} / Alpha Cephei / https://github.com/alphacep/vosk-api")
            print(target.name, target.stat().st_size, hashlib.sha256(data).hexdigest())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("aar", type=Path)
    parser.add_argument("dest", type=Path)
    args = parser.parse_args()
    package(args.aar, args.dest)
