#!/bin/bash
set -euo pipefail

out=${1:?Usage: compile-icon.sh OUTPUT_DIRECTORY}
mkdir "$out"
out=$(cd "$out" && pwd)
cd "$(dirname "$0")"

xcrun --sdk iphoneos actool --compile "$out" \
    --platform iphoneos --minimum-deployment-target 17.0 \
    --target-device iphone --target-device ipad \
    --app-icon Sparrow --output-partial-info-plist "$out/icons.plist" \
    --warnings --notices --errors --output-format human-readable-text \
    Sparrow.icon

xcrun assetutil --info "$out/Assets.car" | python3 -c '
import json, sys
assets = [a for a in json.load(sys.stdin) if a.get("Name") == "Sparrow"]
for device in ("phone", "pad"):
    icons = {a.get("Appearance", "UIAppearanceAny"): a["SHA1Digest"] for a in assets
             if a["AssetType"] == "Icon Image" and a["Idiom"] == device
             and a["PixelWidth"] == a["PixelHeight"] == 1024}
    if len({icons[key] for key in ("UIAppearanceAny", "UIAppearanceDark", "ISAppearanceTintable")}) != 3:
        sys.exit(f"{device}: expected three distinct Sparrow icons")
stacks = {a.get("Appearance") for a in assets if a["AssetType"] == "IconImageStack"}
if not {"UIAppearanceLight", "UIAppearanceDark", "ISAppearanceTintable"} <= stacks:
    sys.exit("Incomplete Sparrow Icon Composer layers")
print("Verified iPhone and iPad artwork and Icon Composer stacks")
'

# Bind the validated output to its source so Jenkins can check it offline.
shasum -a 256 Sparrow.icon/icon.json Sparrow.icon/Assets/* > "$out/SHA256SUMS"
cd "$out"
shasum -a 256 Assets.car icons.plist *.png >> SHA256SUMS
