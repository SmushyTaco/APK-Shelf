#!/bin/bash
set -euo pipefail
image=$1
output=$2
version=$3
scripts=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/app" "$work/cli" "$work/check" "$(dirname "$output")"
ditto "$image" "$work/app/APK Shelf.app"
test -x "$work/app/APK Shelf.app/Contents/MacOS/apk-shelf"
# Keep the application at the path referenced by the optional launcher.
pkgbuild --analyze --root "$work/app" "$work/bundles.plist"
index=0
while /usr/libexec/PlistBuddy -c "Print :$index:RootRelativeBundlePath" "$work/bundles.plist" >/dev/null 2>&1; do
    /usr/libexec/PlistBuddy -c "Set :$index:BundleIsRelocatable false" "$work/bundles.plist"
    index=$((index+1))
done
test "$index" -gt 0
pkgbuild --root "$work/app" --component-plist "$work/bundles.plist" --install-location /Applications \
    --identifier com.smushytaco.apkshelf.app --version "$version" "$work/Application.pkg"
ln -s "/Applications/APK Shelf.app/Contents/MacOS/apk-shelf" "$work/cli/apk-shelf"
install -m 755 "$4/preinstall.sh" "$work/check/preinstall"
pkgbuild --root "$work/cli" --install-location /usr/local/bin --scripts "$work/check" \
    --identifier com.smushytaco.apkshelf.cli --version "$version" "$work/Command.pkg"
sign=()
if [[ -n "${APK_SHELF_INSTALLER_IDENTITY:-}" ]]; then
    sign=(--sign "$APK_SHELF_INSTALLER_IDENTITY" --timestamp)
    if [[ -n "${APK_SHELF_MAC_KEYCHAIN:-}" ]]; then sign+=(--keychain "$APK_SHELF_MAC_KEYCHAIN"); fi
fi
sed "s/HOST_ARCH/$(uname -m)/" "$scripts/distribution.xml" > "$work/distribution.xml"
productbuild --resources "$4/mac" --distribution "$work/distribution.xml" --package-path "$work" \
    ${sign[@]+"${sign[@]}"} "$work/APK-Shelf.pkg"
cp "$work/APK-Shelf.pkg" "$output"
