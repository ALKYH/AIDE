"""Build the embedded app-server for Android using the upstream lockfile and NDK."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tomllib

ROOT = Path(__file__).resolve().parents[1]
REV = "ae78265f08244e7543e783f217a8b07102653208"
TARGETS = {"arm64-v8a": "aarch64-linux-android", "x86_64": "x86_64-linux-android"}


def run(*args, cwd=None, env=None):
    subprocess.run(args, cwd=cwd, env=env, check=True)


def windows_openssl(workspace, cache, target, llvm, env):
    prefix = target.replace("-", "_").upper() + "_OPENSSL_"
    if prefix + "DIR" in env:
        env[prefix + "NO_VENDOR"] = "1"
        env[prefix + "STATIC"] = "1"
        return
    if "AIDE_MSYS2" not in env:
        raise SystemExit("Set AIDE_MSYS2 to an MSYS2 installation with make and perl, or supply " + prefix + "DIR")
    bash = Path(env["AIDE_MSYS2"]) / "usr/bin/bash.exe"
    with (workspace / "Cargo.lock").open("rb") as lock:
        version = next(p["version"] for p in tomllib.load(lock)["package"] if p["name"] == "openssl-src")
    output = cache / "openssl" / version / target
    install = output / "install"
    if not (install / "lib/libssl.a").is_file() or not (install / "lib/libcrypto.a").is_file():
        cargo_home = Path(env.get("CARGO_HOME", Path.home() / ".cargo"))
        src = next(cargo_home.glob(f"registry/src/*/openssl-src-{version}/openssl"), None)
        if src is None:
            metadata = subprocess.check_output(["cargo", "metadata", "--format-version", "1", "--filter-platform", target],
                                               cwd=workspace, env=env)
            package = next(p for p in json.loads(metadata)["packages"] if p["name"] == "openssl-src")
            src = Path(package["manifest_path"]).parent / "openssl"
        run(str(bash), "-lc", 'exec bash "$(cygpath -u "$1")" "${@:2}"', "aide-openssl",
            str(ROOT / "native/build_openssl.sh"), str(src), str(output), str(llvm), target, env=env)
    env[prefix + "DIR"] = str(install)
    env[prefix + "NO_VENDOR"] = "1"
    env[prefix + "STATIC"] = "1"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", default="https://github.com/openai/codex.git")
    parser.add_argument("--ndk", required=True, type=Path)
    parser.add_argument("--abi", choices=TARGETS, nargs="+", default=list(TARGETS))
    args = parser.parse_args()
    cache = ROOT / "native/build"
    checkout = cache / "upstream"
    if not checkout.is_dir():
        cache.mkdir(parents=True, exist_ok=True)
        run("git", "clone", "--no-checkout", "--no-hardlinks", args.source, str(checkout))
        run("git", "checkout", "--detach", REV, cwd=checkout)
    head = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=checkout, text=True).strip()
    if head != REV:
        raise SystemExit(f"Unexpected upstream revision in {checkout}: {head}")
    workspace = checkout / "codex-rs"
    for patch in sorted((ROOT / "native/patches").glob("*.patch")):
        applied = subprocess.run(["git", "apply", "--reverse", "--check", str(patch)], cwd=checkout,
                                 stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        if applied.returncode:
            run("git", "apply", str(patch), cwd=checkout)
    manifest = subprocess.check_output(["git", "show", "HEAD:codex-rs/Cargo.toml"], cwd=checkout, text=True)
    # The standalone V8 host and its experiments are separate executables.
    # Cargo otherwise fetches Chromium submodules when resolving the workspace.
    for member in ["code-mode-host", "code-mode-runtime", "v8-poc"]:
        manifest = manifest.replace(f'    "{member}",\n', "")
    manifest = "\n".join(line for line in manifest.split("\n") if not line.startswith("v8 = { git"))
    # Limit peak LLVM memory for the two crates that instantiate the RPC dispatcher.
    for package in ["aide-codex", "codex-app-server"]:
        manifest += f'\n[profile.release.package.{package}]\nopt-level = 1\ndebug = false\ncodegen-units = 32\n'
    (workspace / "Cargo.toml").write_text(manifest.replace('members = [', 'members = [\n    "aide-codex",', 1), encoding="utf-8")
    shutil.copytree(ROOT / "native/codex", workspace / "aide-codex", dirs_exist_ok=True)
    host = {"win32": "windows", "linux": "linux", "darwin": "darwin"}[sys.platform]
    llvm = args.ndk.resolve() / f"toolchains/llvm/prebuilt/{host}-x86_64/bin"
    exe = ".exe" if host == "windows" else ""
    wrapper = ".cmd" if host == "windows" else ""
    for abi in args.abi:
        target = TARGETS[abi]
        cc = str(llvm / (target + "29-clang" + wrapper))
        if not Path(cc).is_file():
            raise SystemExit(f"Missing NDK compiler: {cc}")
        env = os.environ.copy()
        triple = target.replace("-", "_")
        env.update({
            "PATH": str(llvm) + os.pathsep + env["PATH"],
            "ANDROID_NDK_ROOT": str(args.ndk.resolve()),
            "CARGO_BUILD_JOBS": env.get("CARGO_BUILD_JOBS", "2"),
            "CARGO_PROFILE_RELEASE_LTO": "false",
            "CARGO_TARGET_DIR": str(cache / "target"),
            f"AR_{triple}": str(llvm / ("llvm-ar" + exe)),
            f"CC_{triple}": cc,
            f"CXX_{triple}": str(llvm / (target + "29-clang++" + wrapper)),
            f"CARGO_TARGET_{triple.upper()}_LINKER": cc,
        })
        if host == "windows":
            windows_openssl(workspace, cache, target, llvm, env)
        run("cargo", "build", "--keep-going", "--release", "--target", target, "-p", "aide-codex", cwd=workspace, env=env)
        lib = "libaide_codex.so"
        output = ROOT / "app/build/generated/codex-jni" / abi
        output.mkdir(parents=True, exist_ok=True)
        run(str(llvm / ("clang" + exe)), "--target=" + target + "29", "-shared", "-fPIC", "-Os",
            "-Wl,-z,max-page-size=16384", "-Wl,-soname,libaide_codex_android.so",
            str(ROOT / "native/android_env.c"), "-o", str(output / "libaide_codex_android.so"))
        built = cache / "target" / target / "release" / lib
        elf = subprocess.check_output([str(llvm / ("llvm-readelf" + exe)), "-d", str(built)], text=True)
        needed = set(re.findall(r"\(NEEDED\).*?\[([^\]]+)\]", elf))
        unknown = needed - {"libc.so", "libdl.so", "libm.so", "liblog.so", "libandroid.so",
                            "libz.so", "libc++_shared.so"}
        if unknown:
            raise SystemExit(f"Unpackaged dependency in {abi}: {sorted(unknown)}")
        if "libc++_shared.so" in needed:
            shutil.copy2(llvm.parent / "sysroot/usr/lib" / target / "libc++_shared.so", output)
        staged = output / (lib + ".tmp")
        run(str(llvm / ("llvm-strip" + exe)), "--strip-unneeded", "-o", str(staged), str(built))
        staged.replace(output / lib)


if __name__ == "__main__":
    main()
