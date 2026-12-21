#!/bin/bash
set -euo pipefail

out=${1:?Usage: compile-icon.sh OUTPUT_DIRECTORY}
mkdir "$out"
out=$(cd "$out" && pwd)
cd "$(dirname "$0")"

xcrun ictool --help || true
xcrun ictool render --help || true
xcrun --sdk iphoneos actool --compile "$out" \
    --platform iphoneos --minimum-deployment-target 17.0 \
    --target-device iphone --target-device ipad \
    --app-icon Sparrow --output-partial-info-plist "$out/icons.plist" \
    --warnings --notices --errors --output-format human-readable-text \
    Sparrow.icon

plutil -p "$out/icons.plist"
xcrun assetutil --info "$out/Assets.car" > "$out/renditions.json"
du -h "$out"/*
