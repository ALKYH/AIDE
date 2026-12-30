"""Check a universal APK and any optional local split builds before signing."""
import hashlib
import json
import os
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile


def inspect_apk(path, abis):
    with ZipFile(path) as apk:
        libraries = [n for n in apk.namelist() if n.startswith("lib/")]
        assert not any(n.endswith("/libvosk.so") for n in libraries), path
        actual = {n.split("/")[1] for n in libraries}
        assert actual == abis, (path, actual)
        for abi in abis:
            assert f"lib/{abi}/libjnidispatch.so" in libraries, path
            if abi in {"arm64-v8a", "x86_64"}:
                assert f"lib/{abi}/libaidebash.so" in libraries, path
        dex = [f for f in apk.infolist() if f.filename.endswith(".dex")]
        assert dex and all(f.compress_type == ZIP_DEFLATED for f in dex), path
        assert "assets/runtime.bin" in apk.namelist()
        assert "assets/python/micropython-ulab.wasm" in apk.namelist()
        print(path.name, path.stat().st_size, "bytes", len(dex), "DEX")
        return {f.filename: hashlib.sha256(apk.read(f)).hexdigest() for f in dex}


def main():
    out = Path(__file__).resolve().parents[1] / "app/build/outputs/apk/release"
    metadata = json.loads((out / "output-metadata.json").read_text())
    abis = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
    variants = {}
    versions = set()
    for apk in metadata["elements"]:
        abi = next((f["value"] for f in apk["filters"] if f["filterType"] == "ABI"), None)
        assert abi not in variants
        variants[abi] = inspect_apk(out / apk["outputFile"], {abi} if abi else abis)
        versions.add((apk["versionCode"], apk["versionName"]))
    assert set(variants) in ({None}, abis | {None}) and len(versions) == 1
    code, name = versions.pop()
    if os.environ.get("GITHUB_REF_TYPE") == "tag":
        assert os.environ["GITHUB_REF_NAME"] == "v" + name, (name, code)
    assert all(dex == variants[None] for dex in variants.values())


if __name__ == "__main__":
    main()
