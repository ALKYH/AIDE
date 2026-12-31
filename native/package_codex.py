"""Create deterministic per-ABI GitHub Release assets and the APK's trusted catalog."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import zipfile

ROOT = Path(__file__).resolve().parents[1]
LIBS = ("libaide_codex_android.so", "libaide_codex.so")


def fingerprint(path):
    with path.open("rb") as source:
        return {"size": path.stat().st_size, "sha256": hashlib.file_digest(source, "sha256").hexdigest()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--abis", nargs="+", required=True, choices=("arm64-v8a", "x86_64"))
    parser.add_argument("--offline-goals", action="store_true",
                        help="Pin a local goal-capable engine for import, leaving the download catalog intact.")
    parser.add_argument("--release", help="Existing release containing the pinned offline archive, e.g. v3.5.2")
    args = parser.parse_args()
    if args.release and (not args.offline_goals or not re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+", args.release)):
        parser.error("--release requires --offline-goals and an existing vX.Y.Z release tag")
    if not re.fullmatch(r"codex-engine-[a-zA-Z0-9.-]+", args.tag):
        parser.error("Use an immutable codex-engine-* release tag")
    output = ROOT / "native/build/dist" / args.tag
    output.mkdir(parents=True, exist_ok=True)
    packs = {}
    for abi in args.abis:
        folder = ROOT / "app/build/generated/codex-jni" / abi
        files = {name: folder / name for name in LIBS}
        cpp = folder / "libc++_shared.so"
        if cpp.exists():
            files[cpp.name] = cpp
        libraries = {name: fingerprint(path) for name, path in files.items()}
        files["LICENSE"] = ROOT / "app/src/main/assets/licenses/codex-license.txt"
        files["NOTICE"] = ROOT / "app/src/main/assets/licenses/codex-notice.txt"
        asset = output / f"aide-codex-{abi}.zip"
        with zipfile.ZipFile(asset, "w") as archive:
            for name, path in files.items():
                entry = zipfile.ZipInfo(name)
                entry.create_system = 3
                entry.external_attr = 0o100444 << 16
                entry.compress_type = zipfile.ZIP_DEFLATED
                with path.open("rb") as src, archive.open(entry, "w") as dst:
                    shutil.copyfileobj(src, dst, 1024 * 1024)
        packs[abi] = {"asset": asset.name, **fingerprint(asset), "libraries": libraries}
        print(asset)
    catalog = ROOT / "app/src/main/assets" / ("codex-goals.json" if args.offline_goals else "codex-engines.json")
    manifest = {"tag": args.tag, "packs": packs}
    if args.release:
        manifest["release"] = args.release
    catalog.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
