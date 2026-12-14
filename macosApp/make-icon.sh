#!/bin/bash
set -euo pipefail

artwork=$1
output=$2
work=$(mktemp -d)
trap 'rm -r "$work"' EXIT
iconset="$work/Sparrow.iconset"
mkdir "$iconset"
mkdir -p "$(dirname "$output")"

for size in 16 32 128 256 512; do
    /usr/bin/sips -z "$size" "$size" "$artwork" --out "$iconset/icon_${size}x${size}.png" >/dev/null
    retina=$((2 * size))
    /usr/bin/sips -z "$retina" "$retina" "$artwork" --out "$iconset/icon_${size}x${size}@2x.png" >/dev/null
done
/usr/bin/iconutil --convert icns --output "$output" "$iconset"
