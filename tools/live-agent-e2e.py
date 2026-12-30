"""Opt-in paid model test on a newly installed, disposable AVD. See docs/agent-live-e2e.md."""
import argparse
import hashlib
import json
import os
import uuid
from pathlib import Path
import re
import subprocess
from urllib.parse import urlsplit

APP = "com.alky.aide"
STEPS = "create register reuse files upgrade update recall private drop gone".split()
WORKFLOW_STAGES = ("setup", "generate", "manual", "timed")
WORKFLOW_METRICS = re.compile(
    r"state=(success|failed|stopped) sent=(\d+) turns=(\d+) calls=(\d+) list_ok=(\d+) "
    r"auto=(\d+) usage=(\d+) codex=(\d+) run_ms=(\d+) ms=(\d+)", re.ASCII)


def run_workflow(adb, guard, engine):
    # Each invocation is a new process. In particular, timed must have no Studio
    # Activity and must use the persisted key, workflow, thread and scheduler.
    for stage in WORKFLOW_STAGES:
        guard()
        adb("shell", "am", "force-stop", APP)
        result = adb("shell", "am", "instrument", "-w", "-r",
                     "-e", "class", APP + ".LiveFlowTest", "-e", "flowLive", "yes",
                     "-e", "engine", engine, "-e", "stage", stage,
                     APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=800)
        report = adb("shell", "run-as", APP, "cat", "cache/live-flow-report")
        rows = [line[len(stage) + 1:] for line in report.splitlines() if line.startswith(stage + " ")]
        # Do not print instrumentation output, UI trees, model text, URLs or
        # arbitrary exception messages. Accept only the probe's fixed vocabulary.
        verified = [row for row in rows if re.fullmatch(r"verified=1 ms=[0-9]+", row)]
        valid = "OK (1 test)" in result and len(verified) == 1
        if stage == "generate":
            previews = [row for row in rows if re.fullmatch(r"preview_ms=[0-9]+ ms=[0-9]+", row)]
            shape = [row for row in rows if re.fullmatch(r"shape=condition-loop2-loop2 ms=[0-9]+", row)]
            valid = valid and len(previews) == len(shape) == 1
            for row in previews + shape:
                print(engine, stage, row, flush=True)
        if stage in ("manual", "timed"):
            metrics = [m for row in rows if (m := WORKFLOW_METRICS.fullmatch(row))]
            valid = valid and len(metrics) == 1
            for m in metrics:
                print(engine, stage, m[0], flush=True)
                sent, turns, calls, listed, auto, usage, codex = map(int, m.groups()[1:8])
                valid = (valid and m[1] == "success" and sent == turns == 6
                         and calls >= listed >= 1 and auto > 0 and 1 <= usage <= 6
                         and codex == (6 if engine == "Codex" else 0))
        if stage == "timed":
            rearmed = [row for row in rows if re.fullmatch(r"activity=0 rearmed=1 ms=[0-9]+", row)]
            valid = valid and len(rearmed) == 1
            for row in rearmed:
                print(engine, stage, row, flush=True)
        if not valid:
            for row in rows:
                failure = re.fullmatch(
                    r"failed=(guard|read-only|prepare|structure|open-generator|model-generation|"
                    r"parse-generated-dsl|save|schedule|job-delivery|rearm|open-workflow|manual-run|"
                    r"route|messages|tool-receipt|usage|open-thread) type=\S* ms=([0-9]+)", row)
                if failure:
                    print(engine, stage, "failed=" + failure[1], "ms=" + failure[2], flush=True)
                elif re.fullmatch(r"thread_turns=[0-9]+ ms=[0-9]+", row):
                    print(engine, stage, row, flush=True)
            raise RuntimeError(f"Workflow {stage} did not pass all checks")
        print(engine, stage, verified[0], flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--disposable-avd", required=True, help="Exact AVD name. Clears test app data on exit.")
    parser.add_argument("--tool-version", choices=("1","2"), default="2")
    parser.add_argument("--engine", choices=("Native", "Codex"), required=True)
    probes = parser.add_mutually_exclusive_group()
    probes.add_argument("--learning", action="store_true", help="Probe implicit preferences, repeatable methods, tool reuse and no-save across five cold chats")
    probes.add_argument("--registration", action="store_true", help="Only create knowledge and register, run and verify a Python tool")
    probes.add_argument("--context", action="store_true", help="Only verify the last-request inspector with two paid messages")
    probes.add_argument("--workflow", action="store_true",
                        help="Paid workflow generation and two six-turn runs, including a scheduled job without an Activity")
    parser.add_argument("--provider", required=True, help="OpenCode provider name, not a token")
    parser.add_argument("--model", required=True)
    parser.add_argument("--config", type=Path, default=Path.home()/".config/opencode/opencode.json")
    parser.add_argument("--codex-pack", type=Path, help="Optional pinned offline engine archive (Codex only)")
    parser.add_argument("--language", choices=("zh-Hans", "en"), default="zh-Hans",
                        help="UI language. English is available for the execution probe.")
    probes.add_argument("--execution", action="store_true", help="Real model, dynamic workspace, permission revocation and undo")
    args = parser.parse_args()
    if args.tool_version=="1" and (args.context or args.workflow):
        parser.error("--tool-version 1 is unavailable for context and workflow probes")
    if args.language=="en" and not args.execution:
        parser.error("The older UI drivers use Chinese labels")
    if args.codex_pack and args.engine!="Codex":
        parser.error("--codex-pack requires --engine Codex")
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
        if int(adb("shell", "getprop", "ro.build.version.sdk"))>=33:
            adb("shell", "cmd", "locale", "set-app-locales", APP, "--locales", args.language)
        if args.codex_pack:
            manifest = Path(__file__).resolve().parents[1]/"app/src/main/assets/codex-goals.json"
            packs = json.loads(manifest.read_text(encoding="utf-8"))["packs"].values()
            archive = args.codex_pack.read_bytes()
            digest = hashlib.sha256(archive).hexdigest()
            if not any(p["size"]==len(archive) and p["sha256"]==digest for p in packs):
                raise RuntimeError("The archive does not match the application catalog")
            # A long adb shell stdin stream can be truncated on Windows. Only
            # the public archive goes through /data/local/tmp, never the key.
            remote = "/data/local/tmp/aide-" + uuid.uuid4().hex + ".zip"
            destination = "cache/python-installer/test-engine.zip"
            try:
                adb("push", str(args.codex_pack), remote, timeout=120)
                adb("shell", f"cat {remote} | run-as {APP} sh -c "
                    f"'umask 077; mkdir -p cache/python-installer && cat > {destination}'", timeout=90)
                if adb("shell", "run-as", APP, "sha256sum", destination, timeout=90).split()[0] != digest:
                    raise RuntimeError("Incomplete offline archive on emulator")
            finally:
                adb("shell", "rm", "-f", remote)
        adb("shell", "-T", "run-as", APP, "sh", "-c",
            "'umask 077; mkdir -p cache && cat > cache/live-model.json'", data=payload)
        if args.execution:
            guard()
            result = adb("shell", "am", "instrument", "-w", "-r",
                         "-e", "class", APP + ".LiveExecutionTest", "-e", "executionProbe", "yes",
                         "-e", "engine", args.engine, "-e", "language", args.language, "-e", "toolVersion", args.tool_version,
                         APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=780)
            report = adb("shell", "run-as", APP, "cat", "cache/live-execution")
            for row in report.splitlines():
                if re.fullmatch(r"(?:sample=\d+ bytes=\d+ first=\d+ prompt=-?\d+ cached=-?\d+ calls=\d+|stage=[a-z-]+|ms=\d+ turns=\d+ writes=\d+ approvals=\d+ codex=\d+)",row):
                    print(args.engine,row,flush=True)
            if "OK (1 test)" not in result or "stage=verified" not in report.splitlines():
                location=re.search(r"LiveExecutionTest.kt:\d+",result)
                raise RuntimeError("Execution check failed " + (location[0] if location else ""))
            return
        if args.workflow:
            run_workflow(adb, guard, args.engine)
            return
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
        for step in (("habit", "routine", "make", "repeat", "transient") if args.learning else
                     ("create", "register") if args.registration else STEPS):
            guard()
            adb("shell", "am", "force-stop", APP)
            result = adb("shell", "am", "instrument", "-w", "-r",
                         "-e", "class", APP + ".LiveAgentE2eTest", "-e", "liveProbe", "yes",
                         "-e", "toolVersion", args.tool_version,
                         "-e", "engine", args.engine, "-e", "stage", step,
                         APP + ".test/androidx.test.runner.AndroidJUnitRunner", timeout=620)
            # Print structured metrics only. Neither model text nor provider errors go to stdout.
            report = adb("shell", "run-as", APP, "cat", "cache/live-report")
            metrics = re.search(rf"(?m)^{step} done ms=\d+ approvals=\d+ usage=\d+ codex=\d+", report)
            if "OK (1 test)" not in result or not metrics:
                # Keep enough non-content evidence to identify a missed operation
                # even though the disposable app data is cleared below.
                for event in re.findall(
                        rf"(?m)^{step} (?:outcome=[a-z-]+|\+\d+ [a-z_]+ (?:running|ok|failed)|skills=\d+ memory=\d+ tools=\d+)",
                        report):
                    print(event, flush=True)
                location = re.search(r"LiveAgentE2eTest.kt:\d+", result)
                raise RuntimeError(step + " failed " + (location[0] if location else ""))
            print(args.engine, metrics[0], flush=True)
            if args.learning:
                for event in re.findall(rf"(?m)^{step} (?:\+\d+ [a-z_]+ ok|skills=\d+ memory=\d+ tools=\d+)", report):
                    print(event, flush=True)
    finally:
        guard()
        for package in (APP, APP + ".test"):
            if adb("shell", "pm", "clear", package) != "Success":
                raise RuntimeError(f"Check test data cleanup for {package}")


if __name__ == "__main__":
    main()
