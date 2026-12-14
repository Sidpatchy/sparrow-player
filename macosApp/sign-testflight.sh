#!/bin/bash
set -euo pipefail
umask 022

app=$1
package=$2
keychain=$3
bundle=com.sidpatchy.sparrow.player
runtime_bundle="com.oracle.java.$bundle"
runtime="$app/Contents/runtime"
work=$(mktemp -d)
trap 'rm -r "$work"' EXIT

test "$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$app/Contents/Info.plist")" = "$bundle"
test -f "$runtime/Contents/Info.plist"
test -f "$app/Contents/app/resources/libjniavformat.dylib"

identities=$(/usr/bin/security find-identity -v "$keychain")
app_identity=$(sed -nE 's/^ *[0-9]+\) ([[:xdigit:]]{40}) "(Apple Distribution|3rd Party Mac Developer Application): .*"$/\1/p' <<< "$identities")
installer_identity=$(sed -nE 's/^ *[0-9]+\) [[:xdigit:]]{40} "((3rd Party Mac Developer Installer|Mac Installer Distribution): .*)"$/\1/p' <<< "$identities")
if [[ ! "$app_identity" =~ ^[[:xdigit:]]{40}$ || -z "$installer_identity" || "$installer_identity" == *$'\n'* ]]; then
    echo 'The signing keychain must contain one Mac App Distribution identity and one Mac Installer Distribution identity.' >&2
    exit 1
fi

printf '%s' "$MACOS_PROVISIONING_PROFILE" | /usr/bin/base64 -D > "$app/Contents/embedded.provisionprofile"
/usr/bin/security cms -D -i "$app/Contents/embedded.provisionprofile" -o "$work/app-profile.plist"

python3 - "$work" "$APPLE_TEAM_ID" "$app_identity" "$bundle" <<'PY'
from datetime import datetime, timezone
from hashlib import sha1
from pathlib import Path
import plistlib
import sys

work, team, certificate, app_id = sys.argv[1:]
work = Path(work)
profile = plistlib.loads((work / "app-profile.plist").read_bytes())
allowed = profile["Entitlements"]
qualified = f"{team}.{app_id}"
keychain_groups = allowed.get("keychain-access-groups", [])
if (
    team not in profile["TeamIdentifier"]
    or allowed.get("com.apple.application-identifier") != qualified
    or not (qualified in keychain_groups or f"{team}.*" in keychain_groups)
    or allowed.get("com.apple.security.get-task-allow")
    or allowed.get("get-task-allow")
    or profile.get("ProvisionedDevices")
    or profile.get("ProvisionsAllDevices")
    or profile["ExpirationDate"].replace(tzinfo=timezone.utc) <= datetime.now(timezone.utc)
    or all(sha1(der).hexdigest() != certificate.lower() for der in profile["DeveloperCertificates"])
):
    raise SystemExit(f"Sparrow needs a current Mac App Store profile for {app_id} and the imported certificate.")

app_entitlements = {
    "com.apple.application-identifier": qualified,
    "com.apple.developer.team-identifier": team,
    "keychain-access-groups": [qualified],
    "com.apple.security.app-sandbox": True,
    "com.apple.security.cs.allow-jit": True,
    "com.apple.security.cs.allow-unsigned-executable-memory": True,
    "com.apple.security.network.client": True,
    "com.apple.security.files.user-selected.read-only": True,
}
helper_entitlements = {
    "com.apple.security.app-sandbox": True,
    "com.apple.security.inherit": True,
}
(work / "app.plist").write_bytes(plistlib.dumps(app_entitlements))
(work / "helper.plist").write_bytes(plistlib.dumps(helper_entitlements))
PY

# The JVM is loaded as a library; only Sparrow claims the provisioned app identifier.
/usr/libexec/PlistBuddy -c "Set :CFBundleIdentifier $runtime_bundle" "$runtime/Contents/Info.plist"
sign=(/usr/bin/codesign --force --timestamp --sign "$app_identity" --keychain "$keychain")
spawn_helper="$runtime/Contents/Home/lib/jspawnhelper"
test -f "$spawn_helper"
while IFS= read -r -d '' file; do
    if [[ "$(/usr/bin/file -b "$file")" == *Mach-O* ]]; then
        "${sign[@]}" "$file"
    fi
done < <(find "$app/Contents" -type f ! -path "$spawn_helper" -print0)
"${sign[@]}" --options runtime --entitlements "$work/helper.plist" "$spawn_helper"
"${sign[@]}" "$runtime"
"${sign[@]}" --options runtime --entitlements "$work/app.plist" "$app"
/usr/bin/codesign --verify --deep --strict "$app"

# productbuild installs the bundle as root; other users must be able to read it.
unreadable=$(find "$app" \( -type d ! -perm -005 -o -type f ! -perm -004 \) -print)
if [[ -n "$unreadable" ]]; then
    printf 'App bundle contains files or directories inaccessible to other users:\n%s\n' "$unreadable" >&2
    exit 1
fi

/usr/bin/productbuild --sign "$installer_identity" --keychain "$keychain" \
    --component "$app" /Applications "$package"
/usr/sbin/pkgutil --check-signature "$package"
