#!/bin/bash
set -euo pipefail

artwork=$1
output=$2
work=$(mktemp -d)
trap 'rm -r "$work"' EXIT

xcrun --sdk macosx actool --compile "$work" \
    --platform macosx --target-device mac --minimum-deployment-target 15.0 \
    --app-icon Sparrow --output-partial-info-plist "$work/icons.plist" \
    --warnings --notices --errors --output-format human-readable-text \
    "$artwork"

# jpackage installs the legacy icon itself. Only the catalog goes in --app-content.
test "$(plutil -extract CFBundleIconName raw "$work/icons.plist")" = Sparrow
mkdir -p "$output/Resources"
install -m 644 "$work/Sparrow.icns" "$output/Sparrow.icns"
install -m 644 "$work/Assets.car" "$output/Resources/Assets.car"
