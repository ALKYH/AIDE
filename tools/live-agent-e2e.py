"""Opt-in paid model test on a newly installed, disposable AVD. See docs/agent-live-e2e.md."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
from urllib.parse import urlsplit

APP = "com.alky.aide"
STEPS = "create register reuse files upgrade update recall private drop gone".split()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--disposable-avd", required=True, help="Exact AVD name. Clears test app data on exit.")
    parser.add_argument("--engine", choices=("Native", "Codex"), required=True)
    parser.add_argument("--context", action="store_true", help="Only verify the last-request inspector with two paid messages")
    parser.add_argument("--provider", required=True, help="OpenCode provider name, not a token")
    parser.add_argument("--model", required=True)
    parser.add_argument("--config", type=Path, default=Path.home()/".config/opencode/opencode.json")
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("An isolated emulator is required")
    sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
    program = str(Path(sdk)/"platform-tools/adb") if sdk else "adb"

    def adb(*cmd, data=None, timeout=40):
        p = subprocess.run([program, "-s", args.serial, *cmd], input=data, capture_output=True,
                           timeout=timeout, check=True)
        return p.stdout.decode("utf-8", "replace").strip()

    def guard():
        if (adb("emu", "avd", "name").splitlines()[0] != args.disposable_avd
                or adb("shell", "getprop", "ro.hardware") != "ranchu"):
            raise RuntimeError("Unexpected target")

    guard()
    for folder in ("shared_prefs", "files", "no_backup", "databases", "cache"):
        if adb("shell", "run-as", APP, "sh", "-c",
               f"'if [ -d {folder} ]; then ls -A {folder}; fi'"):
            raise RuntimeError("Requires a fresh debug install. Existing data was left untouched.")
    conf = json.loads(args.config.read_text(encoding="utf-8-sig"))["provider"][args.provider]["options"]
    url, key = conf["baseURL"].rstrip("/"), conf["apiKey"]
    parsed = urlsplit(url)
    if (parsed.scheme != "https" or not parsed.hostname or parsed.username or parsed.query
            or not isinstance(key, str) or not key.strip() or key.startswith("{")):
        raise RuntimeError("Expected an HTTPS endpoint and a configured literal provider key")
    payload = json.dumps(dict(url=url, key=key, model=args.model)).encode()
    try:
        adb("shell", "-T", "run-as", APP, "sh", "-c",
            "'umask 077; mkdir -p cache && cat > cache/live-model.json'", data=payload)
        if args.context:
            guard()
            result = adb("shell", "am", "instrument", "-w", "-r",
                         "-e", "class", APP + ".LiveContextTest", "-e", "contextProbe", "yes",
                         "-e", "engine", args.engine,
                         APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=800)
            report = adb("shell", "run-as", APP, "cat", "cache/context-report")
            for row in report.splitlines():
                if re.fullmatch(r"(turn=[12] ms=\d+ bytes=\d+ input=\d+ cached=-?\d+ output=\d+ total=\d+ estimated=(true|false)|segments=[0-9,]+)", row):
                    print(args.engine, row, flush=True)
            if "OK (1 test)" not in result or "stage=verified" not in report.splitlines():
                location = re.search(r"LiveContextTest.kt:\d+", result)
                raise RuntimeError("Context check failed " + (location[0] if location else ""))
            return
        for step in STEPS:
            guard()
            adb("shell", "am", "force-stop", APP)
            result = adb("shell", "am", "instrument", "-w", "-r",
                         "-e", "class", APP + ".LiveAgentE2eTest", "-e", "liveProbe", "yes",
                         "-e", "engine", args.engine, "-e", "stage", step,
                         APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=620)
            # Print structured metrics only. Neither model text nor provider errors go to stdout.
            report = adb("shell", "run-as", APP, "cat", "cache/live-report")
            metrics = re.search(rf"(?m)^{step} done ms=\d+ approvals=\d+ usage=\d+ codex=\d+", report)
            if "OK (1 test)" not in result or not metrics:
                # Keep enough non-content evidence to identify a missed operation
                # even though the disposable app data is cleared below.
                for event in re.findall(
                        rf"(?m)^{step} (?:\+\d+ [a-z_]+ (?:running|ok|failed)|skills=\d+ memory=\d+ tools=\d+)",
                        report):
                    print(event, flush=True)
                location = re.search(r"LiveAgentE2eTest.kt:\d+", result)
                raise RuntimeError(step + " failed " + (location[0] if location else ""))
            print(args.engine, metrics[0], flush=True)
    finally:
        guard()
        for package in (APP, APP + ".test"):
            if adb("shell", "pm", "clear", package) != "Success":
                raise RuntimeError(f"Check test data cleanup for {package}")


if __name__ == "__main__":
    main()
