#!/bin/bash
set -euo pipefail
mkdir -p preview
export PRIME_SDK_VERSION="$(xcrun --sdk iphonesimulator --show-sdk-version)"
device="$(xcrun simctl list devices available --json | python3 -c '
import json, os, sys
sdk = tuple(map(int, os.environ["PRIME_SDK_VERSION"].split(".")))
choices = []
for runtime, phones in json.load(sys.stdin)["devices"].items():
    if ".iOS-" not in runtime:
        continue
    for phone in phones:
        if phone["name"].startswith("iPhone") and phone["state"] == "Shutdown":
            version = tuple(map(int, runtime.split(".iOS-")[1].split("-")))
            choices.append((version[:2] == sdk[:2], version[0] == sdk[0], version, phone["name"] in ("iPhone 17 Pro", "iPhone 16 Pro"), phone["name"], phone["udid"]))
if not choices:
    sys.exit("No iOS simulator installed")
_, _, version, _, name, udid = max(choices)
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
marker="$data/Documents/prime-check.txt"
xcrun simctl ui "$device" appearance light
for screen in home table wizard slots print dark; do
    if [[ "$screen" == dark ]]; then
        xcrun simctl ui "$device" appearance dark
    fi
    rm -f "$marker"
    SIMCTL_CHILD_PRIME_PREVIEW="$screen" xcrun simctl launch --terminate-running-process \
        "$device" "$bundle" -AppleLanguages '(ru)' -AppleLocale ru_RU
    for count in {1..120}; do
        if [[ -f "$marker" ]]; then break; fi
        sleep 1
    done
    sleep 1
    xcrun simctl io "$device" screenshot --type=png "preview/$screen.png"
    if [[ ! -s "$marker" ]]; then echo "Timed out on $screen"; exit 1; fi
    echo "$screen — $(cat "$marker")"
    grep -qx 'OK' "$marker"
done
cp App/DeviceScanner.html preview/PRIME-iOS-demo.html
python3 Tests/gallery.py
