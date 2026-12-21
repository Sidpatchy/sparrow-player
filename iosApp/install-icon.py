"""Install the verified actool resources in an unsigned xcross IPA before signing."""

import hashlib
import os
import plistlib
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
NATIVE = ROOT / "CompiledIcon"
APP = "Payload/Sparrow.app/"
INFO = APP + "Info.plist"
ICON_KEYS = ("CFBundleIcons", "CFBundleIcons~ipad")


def resources():
    # This replaces the entire app catalog. Never drop other image or color sets.
    if any(p.name not in ("Contents.json", "AppIcon.appiconset")
           for p in (ROOT / "Assets.xcassets").iterdir()):
        sys.exit("Include the additional asset sets in the native compilation first")

    files = {p.name: p for p in NATIVE.glob("*.png")}
    files.update({name: NATIVE / name for name in ("Assets.car", "icons.plist")})
    sources = {p.relative_to(ROOT).as_posix(): p for p in (ROOT / "Sparrow.icon").rglob("*")
               if p.is_file() and not p.name.startswith(".")}
    actual = {name: hashlib.sha256(p.read_bytes()).hexdigest()
              for name, p in {**sources, **files}.items()}
    expected = {}
    for line in (NATIVE / "SHA256SUMS").read_text().splitlines():
        digest, name = line.split(maxsplit=1)
        expected[name] = digest
    if actual != expected:
        sys.exit("Stale or altered iOS icon resources; regenerate with the iOS icon workflow")

    icons = plistlib.loads(files.pop("icons.plist").read_bytes())
    for key in ICON_KEYS:
        primary = icons[key]["CFBundlePrimaryIcon"]
        if primary["CFBundleIconName"] != "Sparrow" or not primary["CFBundleIconFiles"]:
            sys.exit(f"Unexpected primary icon in {key}")
        for base in primary["CFBundleIconFiles"]:
            if not any(name.startswith(base + "@") for name in files):
                sys.exit(f"Missing fallback icon: {base}")
    return {key: icons[key] for key in ICON_KEYS}, {APP + k: p.read_bytes() for k, p in files.items()}


def install(ipa):
    icons, replacements = resources()
    with tempfile.TemporaryDirectory(dir=ipa.parent) as tmp:
        output = Path(tmp) / ipa.name
        with zipfile.ZipFile(ipa) as source, zipfile.ZipFile(output, "w") as target:
            names = source.namelist()
            if len(set(names)) != len(names) or any("_CodeSignature/" in n for n in names):
                sys.exit("Expected an unsigned IPA without duplicate entries")
            raw = source.read(INFO)
            info = plistlib.loads(raw)
            if info["CFBundleIdentifier"] != "com.sidpatchy.sparrow.player":
                sys.exit("Unexpected application identifier")
            if info["CFBundleIcons"]["CFBundlePrimaryIcon"]["CFBundleIconName"] != "AppIcon":
                sys.exit("Expected the xcross AppIcon catalog")
            info.update(icons)
            fmt = plistlib.FMT_BINARY if raw.startswith(b"bplist") else plistlib.FMT_XML
            for entry in source.infolist():
                name = entry.filename
                if name in replacements or (name.startswith(APP + "AppIcon")
                                            and name.endswith(".png") and "/" not in name[len(APP):]):
                    continue
                data = plistlib.dumps(info, fmt=fmt) if name == INFO else source.read(entry)
                target.writestr(entry, data)
            for name, data in replacements.items():
                item = zipfile.ZipInfo(name, source.getinfo(INFO).date_time)
                item.external_attr = 0o100644 << 16
                target.writestr(item, data)
            target.comment = source.comment

        with zipfile.ZipFile(output) as result:
            if (result.testzip() or plistlib.loads(result.read(INFO)) != info
                    or any(result.read(k) != v for k, v in replacements.items())):
                sys.exit("Native iOS icon installation failed verification")
        output.chmod(ipa.stat().st_mode & 0o777)
        os.replace(output, ipa)
    print(f"Installed verified Sparrow light, dark and tinted icons in build {info['CFBundleVersion']}")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("Usage: install-icon.py Sparrow-unsigned.ipa")
    install(Path(sys.argv[1]))
