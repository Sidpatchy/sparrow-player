#!/bin/bash
set -euo pipefail
umask 022

scripts=$(cd "$(dirname "$0")" && pwd)
cd "${RUNNER_TEMP:?}"
keychain="$HOME/Library/Keychains/signing_temp.keychain-db"
bundle=com.sidpatchy.sparrow.player
app=Payload/SparrowTV.app
ditto -x -k SparrowTV-unsigned.ipa .
test "$(plutil -extract CFBundleIdentifier raw "$app/Info.plist")" = "$bundle"
test "$(plutil -extract DTPlatformName raw "$app/Info.plist")" = appletvos
test "$(plutil -extract UIDeviceFamily.0 raw "$app/Info.plist")" = 3
echo "Signing Sparrow Theater $(plutil -extract CFBundleShortVersionString raw "$app/Info.plist") ($(plutil -extract CFBundleVersion raw "$app/Info.plist"))"

identity=$(security find-identity -v -p codesigning "$keychain" |
    sed -nE 's/^ *[0-9]+\) ([[:xdigit:]]{40}) "Apple Distribution: .*"$/\1/p')
if [[ ! $identity =~ ^[[:xdigit:]]{40}$ ]]; then
    echo 'Expected one Apple Distribution identity in the signing keychain.' >&2
    exit 1
fi

profile="$app/embedded.mobileprovision"
if [[ -n ${TVOS_PROVISIONING_PROFILE:-} ]]; then
    printf '%s' "$TVOS_PROVISIONING_PROFILE" | base64 -D > "$profile"
elif ! node "$scripts/store-profile.mjs" "$bundle" "$identity" "$profile"; then
    echo "::error::Have an Apple team admin create a tvOS App Store profile for $bundle with the iOS distribution certificate. Set TVOS_PROVISIONING_PROFILE (base64) in testflight and re-run failed jobs."
    exit 1
fi
unset TVOS_PROVISIONING_PROFILE ASC_PRIVATE_KEY
chmod 644 "$profile"
security cms -D -i "$profile" -o tvos-profile.plist
python3 - "$APPLE_TEAM_ID" "$bundle" "$identity" <<'PY'
from datetime import datetime, timezone
from hashlib import sha1
from pathlib import Path
import plistlib
import sys

team, bundle, identity = sys.argv[1:]
profile = plistlib.loads(Path("tvos-profile.plist").read_bytes())
allowed = profile["Entitlements"]
qualified = f"{team}.{bundle}"
groups = allowed.get("keychain-access-groups", [])
if (
    "tvOS" not in profile["Platform"]
    or team not in profile["TeamIdentifier"]
    or allowed.get("application-identifier") != qualified
    or allowed.get("com.apple.developer.team-identifier") != team
    or not (qualified in groups or f"{team}.*" in groups)
    or allowed.get("get-task-allow") is not False
    or allowed.get("beta-reports-active") is not True
    or profile.get("ProvisionedDevices")
    or profile.get("ProvisionsAllDevices")
    or profile["ExpirationDate"].replace(tzinfo=timezone.utc) <= datetime.now(timezone.utc)
    or all(sha1(cert).hexdigest() != identity.lower() for cert in profile["DeveloperCertificates"])
):
    raise SystemExit("Profile must authorize this Apple Distribution certificate and Sparrow for tvOS TestFlight.")

Path("tvos-entitlements.plist").write_bytes(plistlib.dumps({
    "application-identifier": qualified,
    "com.apple.developer.team-identifier": team,
    "keychain-access-groups": [qualified],
    "get-task-allow": False,
    "beta-reports-active": True,
}))
PY

sign=(codesign --force --sign "$identity" --keychain "$keychain" --timestamp=none)
for framework in "$app"/Frameworks/*.framework; do
    "${sign[@]}" "$framework"
done
"${sign[@]}" --entitlements tvos-entitlements.plist --generate-entitlement-der "$app"
codesign --verify --deep --strict "$app"
ditto -c -k --keepParent Payload SparrowTV-TestFlight.ipa
