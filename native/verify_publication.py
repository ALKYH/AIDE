"""Verify locally signed AIDE release downloads, without a signing key."""
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys
from zipfile import ZipFile

from verify_release import inspect_apk
from offline_assets import check_assets

CERT = "f1a61ee8bab571e1e9d4c60dd77e181d21fd9f2a00d42ae52a9aaaed941cba0f"
ABIS = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}


def verify(folder, tag, tools):
    assert re.fullmatch(r"v\d+\.\d+\.\d+", tag)
    gradle = (Path(__file__).resolve().parents[1] / "app/build.gradle.kts").read_text(encoding="utf8")
    code = re.search(r"versionCode\s*=\s*(\d+)", gradle)[1]
    assert re.search(r'versionName\s*=\s*"([^"]+)"', gradle)[1] == tag[1:]
    apks = {f"AIDE-{tag}-{edition}.apk": ABIS for edition in ("lite", "full")}
    expected = set(apks) | {"AIDE-Termux-Bash-5.3.20-sources.zip"}
    assert {f.name for f in folder.iterdir()} == expected | {"SHA256SUMS.txt"}
    sums = (folder / "SHA256SUMS.txt").read_text(encoding="utf8").splitlines()
    # Only read allowlisted filenames. Never execute a downloaded checksum manifest.
    assert len(sums) == len(expected)
    assert set(sums) == {hashlib.sha256((folder / n).read_bytes()).hexdigest() + "  " + n for n in expected}
    dex = []
    for name, abis in apks.items():
        apk = folder / name
        signer = tools / ("apksigner.bat" if os.name == "nt" else "apksigner")
        result = subprocess.check_output([signer, "verify", "--print-certs", apk], text=True)
        assert re.findall(r"^(?:V\d+(?:\.\d+)? )?Signer(?: #\d+)?:? certificate SHA-256 digest: (\w+)$", result, re.M) == [CERT], name
        subprocess.run([tools / "zipalign", "-c", "-P", "16", "4", apk], check=True)
        info = subprocess.check_output([tools / "aapt2", "dump", "badging", apk]).decode("utf8")
        assert info.startswith(f"package: name='com.alky.aide' versionCode='{code}' versionName='{tag[1:]}'"), name
        check_assets(apk, name.endswith("-full.apk"))
        dex.append(inspect_apk(apk, abis))
    assert all(d == dex[0] for d in dex)
    # Apart from signatures and offline payloads both editions must be identical.
    def core(filename):
        with ZipFile(folder / filename) as archive:
            return {n: hashlib.sha256(archive.read(n)).digest() for n in archive.namelist()
                    if not n.startswith(("assets/offline/", "META-INF/"))}
    lite, full = apks
    assert core(lite) == core(full)
    print(tag, len(expected), "verified downloads")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run verification without Python optimization")
    verify(Path(sys.argv[1]), sys.argv[2], Path(sys.argv[3]))
