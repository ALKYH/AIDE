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
trap 'xcrun simctl delete "$device"' EXIT
# A fresh runtime can spend minutes finishing unrelated setup after the
# installer is already available. Wait for the services we actually use.
echo "Starting simulator $device"
xcrun simctl boot "$device"
for attempt in {1..60}; do
  if xcrun simctl install "$device" "$app"; then break; fi
  if [[ "$attempt" == 60 ]]; then exit 1; fi
  sleep 2
done
bundle=com.alky.aide
data="$(xcrun simctl get_app_container "$device" "$bundle" data)"
launch() {
  for attempt in {1..30}; do
    if result="$(xcrun simctl launch "$device" "$bundle")"; then
      echo "$result" | awk '{print $NF}'
      return 0
    fi
    sleep 2
  done
  return 1
}
capture_editor() {
  local frame="$1"
  for attempt in {1..30}; do
    sleep 3
    kill -0 "$pid"
    if xcrun simctl io "$device" screenshot "$frame" && "$check" "$frame"; then
      return 0
    fi
  done
  echo "Editor did not become visible" >&2
  return 1
}
echo "Opening the sample workspace"
pid="$(launch)"
for attempt in {1..30}; do
  if [[ -s "$data/Documents/AIDE/Main.kt" ]]; then break; fi
  sleep 1
done
grep 'Hello, AIDE!' "$data/Documents/AIDE/Main.kt"
capture_editor ios-start.png
xcrun simctl terminate "$device" "$bundle"
echo 'fun main() = println("Reopen")' > "$data/Documents/AIDE/Main.kt"
echo "Reopening the edited file"
pid="$(launch)"
capture_editor ios-reopen.png
grep 'Reopen' "$data/Documents/AIDE/Main.kt"
