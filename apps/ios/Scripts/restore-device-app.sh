#!/bin/sh
# Replace the isolated performance host with an ordinary development-signed app.
# Installing over the same bundle preserves the user's Documents/SQLite/Keychain.
set -eu
root="$(CDPATH= cd -- "$(dirname -- "$0")/../../.." && pwd)"
if [ "${1:-}" != --build-locked ]; then
    mkdir -p "$root/artifacts/.build"
    exec ruby "$root/scripts/with-build-lock.rb" "$root/artifacts/.build/ios-build.lock" sh "$0" --build-locked
fi
device="${XLIB_IOS_DEVICE_UDID:?Set the connected iPhone UDID}"
team="${XLIB_IOS_DEVELOPMENT_TEAM:?Set the existing development team}"
derived="${XLIB_DOCUMENT_DERIVED_DATA:?Set the measured build derived-data folder}"
output="${XLIB_DOCUMENT_RESTORE_OUTPUT:-$root/artifacts/ios-device-restore}"
mkdir -p "$output"
sh "$root/scripts/prepare-build-version.sh" ios
xcodebuild -project "$root/apps/ios/XLibReader.xcodeproj" -scheme XLibReader \
    -configuration Release -destination "platform=iOS,id=$device" -derivedDataPath "$derived" \
    -allowProvisioningUpdates DEVELOPMENT_TEAM="$team" ENABLE_TESTABILITY=NO \
    'OTHER_SWIFT_FLAGS=$(inherited)' build > "$output/build.log" 2>&1
app="$derived/Build/Products/Release-iphoneos/XLibReader.app"
codesign --verify --deep --strict "$app"
xcrun devicectl device install app --device "$device" "$app" > "$output/install.log"
printf 'Ordinary app restored; no user data removed.\n'
