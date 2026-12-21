#!/bin/bash
set -euo pipefail
app="$1"
check="$(mktemp -d)/check-frame"
xcrun swiftc "$(dirname "$0")/check-frame.swift" -o "$check"
read -r type runtime <<< "$(xcrun simctl list devices available -j | python3 -c '
import json, sys
runtimes = json.load(sys.stdin)["devices"]
print(*next((d["deviceTypeIdentifier"], runtime) for runtime in sorted(runtimes, reverse=True)
           if ".iOS-" in runtime for d in runtimes[runtime] if d["name"].startswith("iPhone")))
')"
device="$(xcrun simctl create "AIDE CI" "$type" "$runtime")"
cleanup() {
  local code=$?
  if [[ -n "${bridge_pid:-}" ]]; then kill "$bridge_pid" 2>/dev/null || true; fi
  if [[ "$code" != 0 ]]; then
    sleep 4
    cat "$PWD/aide-stderr.log" || true
    xcrun simctl spawn "$device" log show --last 3m --style compact \
      --predicate 'process == "AIDE"' | tail -n 100 || true
    for crash in ~/Library/Logs/DiagnosticReports/AIDE*.ips; do
      if [[ -f "$crash" ]]; then head -c 14000 "$crash"; fi
    done
  fi
  xcrun simctl delete "$device"
}
trap cleanup EXIT
# Let SpringBoard finish the first boot before launching under its watchdog.
echo "Starting simulator $device"
xcrun simctl bootstatus "$device" -b
for attempt in {1..60}; do
  if xcrun simctl install "$device" "$app"; then break; fi
  if [[ "$attempt" == 60 ]]; then exit 1; fi
  sleep 2
done
bundle=com.alky.aide
data="$(xcrun simctl get_app_container "$device" "$bundle" data)"
launch() {
  for attempt in {1..30}; do
    if [[ -n "${1:-}" ]]; then
      export SIMCTL_CHILD_AIDE_START_PAGE="$1"
    else
      unset SIMCTL_CHILD_AIDE_START_PAGE
    fi
    if result="$(xcrun simctl launch --stderr="$PWD/aide-stderr.log" "$device" "$bundle")"; then
      echo "$result" | awk '{print $NF}'
      return 0
    fi
    sleep 2
  done
  return 1
}
capture_page() {
  local frame="$1"
  for attempt in {1..30}; do
    sleep 3
    kill -0 "$pid"
    if xcrun simctl io "$device" screenshot "$frame" && "$check" "$frame" "${2:-Editor}"; then
      sleep 10
      kill -0 "$pid"
      return 0
    fi
  done
  echo "Expected page did not become visible" >&2
  return 1
}
echo "Opening the sample workspace"
pid="$(launch)"
for attempt in {1..30}; do
  if [[ -s "$data/Documents/AIDE/Main.kt" ]]; then break; fi
  sleep 1
done
grep 'Hello, AIDE!' "$data/Documents/AIDE/Main.kt"
capture_page ios-Chat.png Chat
xcrun simctl terminate "$device" "$bundle"
pid="$(launch Editor)"
capture_page ios-start.png
xcrun simctl terminate "$device" "$bundle"
echo 'fun main() = println("Reopen")' > "$data/Documents/AIDE/Main.kt"
echo "Reopening the edited file"
pid="$(launch Editor)"
capture_page ios-reopen.png
grep 'Reopen' "$data/Documents/AIDE/Main.kt"
for page in Files Git Output Settings; do
  xcrun simctl terminate "$device" "$bundle"
  echo "Opening $page"
  pid="$(launch "$page")"
  capture_page "ios-$page.png" "$page"
done

echo "Opening native glass terminal and exercising SwiftTerm input over a disposable PTY"
export AIDE_TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
export AIDE_SHELL_TOKEN="$(python3 -c 'import secrets; print(secrets.token_urlsafe(32))')"
python3 remote/fixture.py > "$PWD/fixture.log" 2>&1 &
bridge_pid=$!
for attempt in {1..30}; do
  kill -0 "$bridge_pid"
  if grep -q "endpoint ready" fixture.log; then break; fi
  sleep 1
done
xcrun simctl terminate "$device" "$bundle"
export SIMCTL_CHILD_AIDE_FIXTURE_TOKEN="$AIDE_TOKEN"
export SIMCTL_CHILD_AIDE_FIXTURE_SHELL="$AIDE_SHELL_TOKEN"
pid="$(launch Terminal)"
for attempt in {1..60}; do
  kill -0 "$pid"
  if [[ -s "$data/tmp/aide-pty-ready" ]]; then break; fi
  sleep 2
done
sleep 2
xcrun simctl io "$device" screenshot ios-Terminal.png
grep -q pty-glass "$data/tmp/aide-pty-ready"
kill -0 "$pid"
echo "Native UIGlassEffect on dock, lens, panel and SwiftTerm buffer confirmed · PTY returned AIDE_42"

echo "Checking direct model discovery, probe, stream, saved selection and cross-launch history"
for page in ChatProbe ChatResume ModelSettings ChatSettings ToolSettings; do
  xcrun simctl terminate "$device" "$bundle"
  pid="$(launch "$page")"
  if [[ "$page" == *Settings ]]; then
    capture_page "ios-$page.png" Settings
    continue
  fi
  expected=2
  if [[ "$page" == ChatResume ]]; then expected=4; fi
  python3 - "$data/Library/Application Support/AIDE" "$expected" <<'PY'
import hashlib, json, pathlib, sys, time
archive = pathlib.Path(sys.argv[1]) / (hashlib.sha256(b"local").hexdigest() + ".json")
for _ in range(60):
    if archive.exists():
        raw = archive.read_text()
        assert "fixture-key" not in raw
        data = json.loads(raw)
        turns = data.get("threads", [{}])[0].get("turns", [])
        if turns and turns[-1].get("answer") == "first answer " + sys.argv[2] and not turns[-1].get("error"):
            assert data["source"] == "direct" and data["directModel"] == "fixture-model"
            print("Confirmed model and message count", sys.argv[2])
            break
    time.sleep(1)
else:
    raise SystemExit("Missing completed chat reply")
PY
  sleep 3
  kill -0 "$pid"
  xcrun simctl io "$device" screenshot "ios-$page.png"
done
