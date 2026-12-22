#!/bin/bash
set -euo pipefail
mkdir -p preview
device="$(xcrun simctl list devices available --json | python3 -c '
import json, sys
choices = []
for runtime, phones in json.load(sys.stdin)["devices"].items():
    if ".iOS-" not in runtime:
        continue
    for phone in phones:
        if phone["name"].startswith("iPhone") and phone["state"] == "Shutdown":
            version = tuple(map(int, runtime.split(".iOS-")[1].split("-")))
            choices.append((version, phone["name"] in ("iPhone 17 Pro", "iPhone 16 Pro"), phone["name"], phone["udid"]))
if not choices:
    sys.exit("No iOS simulator installed")
version, _, name, udid = max(choices)
print(name, "iOS", ".".join(map(str, version)), file=sys.stderr)
print(udid)
')"
xcrun simctl boot "$device"
trap 'xcrun simctl shutdown "$device" || true' EXIT
xcodebuild -quiet -project DeviceScanner.xcodeproj -scheme DeviceScanner \
  -configuration Debug -destination "id=$device" -derivedDataPath build build
xcrun simctl bootstatus "$device" -b
app=build/Build/Products/Debug-iphonesimulator/DeviceScanner.app
cmp App/DeviceScanner.html "$app/DeviceScanner.html"
bundle=com.example.devicescanner.pnr.ios
xcrun simctl install "$device" "$app"
data="$(xcrun simctl get_app_container "$device" "$bundle" data)"
mkdir -p "$data/Documents"
xcrun simctl ui "$device" appearance light
wait_for_screen() {
    local marker="$data/Documents/prime-$1.txt"
    for count in {1..180}; do
        if [[ -s "$marker" ]]; then return 0; fi
        sleep 1
    done
    return 1
}
for attempt in 1 2 3; do
    echo "Starting PRIME, attempt $attempt"
    rm -f "$data"/Documents/prime-*.txt
    if SIMCTL_CHILD_PRIME_PREVIEW=suite xcrun simctl launch --terminate-running-process \
        "$device" "$bundle" -AppleLanguages '(ru)' -AppleLocale ru_RU && wait_for_screen home; then
        break
    fi
    if [[ "$attempt" == 3 ]]; then
        echo "No response from WebKit after three starts"
        xcrun simctl io "$device" screenshot --type=png preview/diagnostic.png
        exit 1
    fi
done
for screen in home table wizard slots print dark; do
    marker="$data/Documents/prime-$screen.txt"
    if ! wait_for_screen "$screen"; then echo "Timed out on $screen"; exit 1; fi
    echo "$screen — $(cat "$marker")"
    sleep 1
    xcrun simctl io "$device" screenshot --type=png "preview/$screen.png"
    grep -qx 'OK' "$marker"
    if [[ "$screen" == print ]]; then xcrun simctl ui "$device" appearance dark; fi
    rm -f "$marker"
done
cp App/DeviceScanner.html preview/PRIME-iOS-demo.html
python3 Tests/gallery.py
