#!/usr/bin/env bash
# Create a device-only IPA for personal re-signing, without Apple credentials.
set -euo pipefail
cd "$(dirname "$0")/.."
./gradlew -PiosOnly --max-workers=2 :shared:linkReleaseFrameworkIosArm64
xcodegen generate --spec iosApp/project.yml
xcodebuild -project iosApp/AIDE.xcodeproj -scheme AIDE -configuration Release \
  -destination 'generic/platform=iOS' -derivedDataPath build/ios-device \
  ARCHS=arm64 CODE_SIGNING_ALLOWED=NO build
stage="$(mktemp -d)"
trap 'rm -rf "$stage"' EXIT
app="$stage/Payload/AIDE.app"
mkdir -p "$stage/Payload"
ditto build/ios-device/Build/Products/Release-iphoneos/AIDE.app "$app"
version="$(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' "$app/Info.plist")"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
if [[ "${GITHUB_REF_TYPE:-}" == tag ]]; then
  [[ "$GITHUB_REF_NAME" == "ios-v$version" ]]
fi
xcrun lipo -verify_arch arm64 "$app/AIDE"
xcrun vtool -show-build "$app/AIDE" | grep -E 'platform +IOS$'
# SwiftTerm and the shared framework are statically linked.
if [[ -d "$app/Frameworks" ]]; then
  for item in "$app"/Frameworks/*.framework "$app"/Frameworks/*.dylib; do
    if [[ -e "$item" ]]; then codesign --force --timestamp=none --sign - "$item"; fi
  done
fi
codesign --force --timestamp=none --sign - "$app"
codesign --verify --deep --strict --verbose=2 "$app"
package="AIDE-v$version-ios-arm64-resign.ipa"
out="$PWD/build/ipa"
mkdir -p "$out"
(cd "$stage" && /usr/bin/zip -qry "$package" Payload)
unzip -q "$stage/$package" -d "$stage/check"
codesign --verify --deep --strict "$stage/check/Payload/AIDE.app"
python3 - "$stage/$package" "$version" <<'PY'
import sys, plistlib, zipfile
with zipfile.ZipFile(sys.argv[1]) as ipa:
    root = "Payload/AIDE.app/"
    info = plistlib.loads(ipa.read(root + "Info.plist"))
    assert info["CFBundleIdentifier"] == "com.alky.aide"
    assert info["CFBundleShortVersionString"] == sys.argv[2]
    assert info["DTPlatformName"] == "iphoneos"
    assert info["CFBundleSupportedPlatforms"] == ["iPhoneOS"]
    assert root + "embedded.mobileprovision" not in ipa.namelist()
    assert ipa.getinfo(root + "AIDE").external_attr >> 16 & 0o111
    print(info["CFBundleIdentifier"], info["MinimumOSVersion"], info["DTPlatformName"])
PY
cp "$stage/$package" "$out/"
(cd "$out" && shasum -a 256 "$package" > "$package.sha256")
