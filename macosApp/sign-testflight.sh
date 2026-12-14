#!/bin/bash
set -euo pipefail
umask 077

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
printf '%s' "$MACOS_RUNTIME_PROVISIONING_PROFILE" | /usr/bin/base64 -D > "$runtime/Contents/embedded.provisionprofile"
/usr/bin/security cms -D -i "$app/Contents/embedded.provisionprofile" -o "$work/app-profile.plist"
/usr/bin/security cms -D -i "$runtime/Contents/embedded.provisionprofile" -o "$work/runtime-profile.plist"

python3 - "$work" "$APPLE_TEAM_ID" "$app_identity" "$bundle" "$runtime_bundle" <<'PY'
from datetime import datetime, timezone
from hashlib import sha1
from pathlib import Path
import plistlib
import sys

work, team, certificate, app_id, runtime_id = sys.argv[1:]
work = Path(work)
for component, bundle_id in (("app", app_id), ("runtime", runtime_id)):
    profile = plistlib.loads((work / f"{component}-profile.plist").read_bytes())
    allowed = profile["Entitlements"]
    qualified = f"{team}.{bundle_id}"
    if (
        team not in profile["TeamIdentifier"]
        or allowed.get("com.apple.application-identifier") != qualified
        or allowed.get("com.apple.security.get-task-allow")
        or allowed.get("get-task-allow")
        or profile.get("ProvisionedDevices")
        or profile.get("ProvisionsAllDevices")
        or profile["ExpirationDate"].replace(tzinfo=timezone.utc) <= datetime.now(timezone.utc)
        or all(sha1(der).hexdigest() != certificate.lower() for der in profile["DeveloperCertificates"])
    ):
        raise SystemExit(f"The {component} needs a current Mac App Store profile for {bundle_id} and the imported certificate.")

    entitlements = {
        "com.apple.application-identifier": qualified,
        "com.apple.developer.team-identifier": team,
        "com.apple.security.app-sandbox": True,
        "com.apple.security.cs.allow-jit": True,
        "com.apple.security.cs.allow-unsigned-executable-memory": True,
    }
    if component == "app":
        entitlements["com.apple.security.network.client"] = True
        entitlements["com.apple.security.files.user-selected.read-only"] = True
    (work / f"{component}.plist").write_bytes(plistlib.dumps(entitlements))
PY

# Give the nested JVM the same identity as its own App Store profile.
/usr/libexec/PlistBuddy -c "Set :CFBundleIdentifier $runtime_bundle" "$runtime/Contents/Info.plist"
sign=(/usr/bin/codesign --force --timestamp --sign "$app_identity" --keychain "$keychain")
while IFS= read -r -d '' file; do
    if [[ "$(/usr/bin/file -b "$file")" == *Mach-O* ]]; then
        "${sign[@]}" "$file"
    fi
done < <(find "$app/Contents" -type f -print0)
"${sign[@]}" --options runtime --entitlements "$work/runtime.plist" "$runtime"
"${sign[@]}" --options runtime --entitlements "$work/app.plist" "$app"
/usr/bin/codesign --verify --deep --strict "$app"

/usr/bin/productbuild --sign "$installer_identity" --keychain "$keychain" \
    --component "$app" /Applications "$package"
/usr/sbin/pkgutil --check-signature "$package"
