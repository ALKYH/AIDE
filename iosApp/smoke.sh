#!/bin/bash
set -euo pipefail
app="$1"
device="$(xcrun simctl list devices available -j | python3 -c '
import json, sys
runtimes = json.load(sys.stdin)["devices"]
print(next(d["udid"] for runtime in sorted(runtimes, reverse=True)
           if ".iOS-" in runtime for d in runtimes[runtime] if d["name"].startswith("iPhone")))
')"
xcrun simctl bootstatus "$device" -b
xcrun simctl install "$device" "$app"
bundle=com.alky.aide
data="$(xcrun simctl get_app_container "$device" "$bundle" data)"
pid="$(xcrun simctl launch "$device" "$bundle" | awk '{print $NF}')"
for attempt in {1..30}; do
  if [[ -s "$data/Documents/AIDE/Main.kt" ]]; then break; fi
  sleep 1
done
grep 'Hello, AIDE!' "$data/Documents/AIDE/Main.kt"
sleep 3
kill -0 "$pid"
xcrun simctl io "$device" screenshot ios-start.png
xcrun simctl terminate "$device" "$bundle"
echo 'fun main() = println("Reopen")' > "$data/Documents/AIDE/Main.kt"
pid="$(xcrun simctl launch "$device" "$bundle" | awk '{print $NF}')"
sleep 5
kill -0 "$pid"
grep 'Reopen' "$data/Documents/AIDE/Main.kt"
xcrun simctl io "$device" screenshot ios-reopen.png
