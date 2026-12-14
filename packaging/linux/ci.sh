#!/usr/bin/env bash
set -euo pipefail
# Use a throwaway login keyring on the isolated CI session bus.
export XDG_DATA_HOME="$RUNNER_TEMP/test-data"
export FLATPAK_USER_DIR="$HOME/.local/share/flatpak"
mkdir -p "$XDG_DATA_HOME"
printf '%s' "ephemeral-ci-only" | gnome-keyring-daemon --unlock --components=secrets
gnome-keyring-daemon --start --components=secrets
# A cold runner can hit Maven Central's rate limit while resolving Gradle plugins.
# Retry only dependency throttling, never a failing test or packaging task.
gradle_log="$RUNNER_TEMP/gradle-build.log"
for delay in 30 90 0; do
    if bash ./gradlew --no-daemon --console=plain test packageAll 2>&1 | tee "$gradle_log"; then
        break
    fi
    if [[ $delay == 0 ]] || ! grep -q 'Received status code 429' "$gradle_log" ||
        grep -q '^> Task .* FAILED' "$gradle_log"; then
        exit 1
    fi
    echo "::warning::Dependency repository rate-limited this runner. Retrying in $delay seconds."
    sleep "$delay"
done
sh packaging/check-locales.sh
export APK_SHELF_HOME="$RUNNER_TEMP/empty shelf"
build/linux/apk-shelf/bin/apk-shelf --version
build/linux/apk-shelf/bin/apk-shelf list --json | python3 -c 'import json,sys; x=json.load(sys.stdin); assert x["ok"] and not x["data"]'
# Inspect the actual payloads on each architecture, without installing system packages.
svg="$PWD/src/main/resources/com/smushytaco/apkshelf/mark.svg"
pngs="$PWD/build/generated/branding/linux"
slots=(32x32 48x48 64x64 128x128 256x256 512x512 512x512@2)
python3 - "$pngs" "${slots[@]}" <<'PY'
from pathlib import Path
from struct import unpack
import sys
for slot in sys.argv[2:]:
    icon = Path(sys.argv[1]) / (slot + ".png")
    size = 1024 if slot == "512x512@2" else int(slot.split("x")[0])
    header = icon.read_bytes()[:24]
    assert header.startswith(b"\x89PNG\r\n\x1a\n") and unpack(">II", header[16:24]) == (size, size), icon
PY
id=com.smushytaco.apkshelf
metadata="$PWD/build/generated/installer/linux"
check_metadata() {
    cmp "$metadata/$id.metainfo.xml" "$1/metainfo/$id.metainfo.xml"
    cmp "$metadata/$id.desktop" "$1/applications/$id.desktop"
}
check_icons() {
    local share=$1 name=$2 format=${3:-} entry="$1/applications/$2.desktop" slot icon
    desktop-file-validate "$entry"
    grep -Fxq "Icon=$name" "$entry"
    cmp "$svg" "$share/icons/hicolor/scalable/apps/$name.svg"
    for slot in "${slots[@]}"; do
        icon="$share/icons/hicolor/$slot/apps/$name.png"
        if [[ $format == flatpak && $slot == 512x512@2 ]]; then
            test ! -e "$icon"
        else
            cmp "$pngs/$slot.png" "$icon"
        fi
    done
}
cd build/distributions
tmp=$(mktemp -d "$RUNNER_TEMP/desktop-test.XXXXXXXX")
trap 'rm -rf -- "$tmp"' EXIT
dpkg-deb --info ./*.deb
dpkg-deb -x ./*.deb "$tmp/deb"
dpkg-deb -f ./*.deb Description > "$tmp/description"
sed '1s/^Description: //' "$metadata/description" | cmp - "$tmp/description"
unzip -q ./*.apt-i18n.zip -d "$tmp/apt"
diff -r "$metadata/i18n" "$tmp/apt/i18n"
rpm -qpi ./*.rpm
rpm -qp --queryformat '[%{HEADERI18NTABLE}\n]' ./*.rpm > "$tmp/locales"
for index in "$metadata"/i18n/Translation-*; do
    locale=${index##*Translation-}
    if [[ $locale != en ]]; then grep -Fxq "$locale" "$tmp/locales"; fi
done
mkdir "$tmp/rpm"
rpm2cpio ./*.rpm | (cd "$tmp/rpm" && cpio -idm --quiet --no-absolute-filenames)
for root in "$tmp/deb" "$tmp/rpm"; do
    check_metadata "$root/usr/share"
    check_icons "$root/usr/share" "$id"
    grep -Fxq 'Exec=apk-shelf' "$root/usr/share/applications/$id.desktop"
    test "$(readlink "$root/usr/bin/apk-shelf")" = /opt/apk-shelf/bin/apk-shelf
    "$root/opt/apk-shelf/bin/apk-shelf" --version
done

tar -xzf ./*.tar.gz -C "$tmp"
portable="$tmp/APK Shelf"
mv "$tmp/apk-shelf" "$portable"
"$portable/bin/apk-shelf" --version
"$portable/bin/apk-shelf" install-cli --bin "$RUNNER_TEMP/cli bin"
"$RUNNER_TEMP/cli bin/apk-shelf" --version
"$portable/bin/apk-shelf" uninstall-cli --bin "$RUNNER_TEMP/cli bin"
test ! -L "$RUNNER_TEMP/cli bin/apk-shelf"
check_metadata "$portable/share"
check_icons "$portable/share" "$id"
(
    export XDG_DATA_HOME="$tmp/user data"
    "$portable/install-desktop.sh"
    check_icons "$XDG_DATA_HOME" "$id.portable"
    entry="$XDG_DATA_HOME/applications/$id.portable.desktop"
    grep -Fxq "Exec=\"$portable/bin/apk-shelf\"" "$entry"
    mv "$portable" "$tmp/moved"
    "$tmp/moved/install-desktop.sh"
    grep -Fxq "Exec=\"$tmp/moved/bin/apk-shelf\"" "$entry"
    "$tmp/moved/install-desktop.sh" --remove
    test ! -e "$entry"
    test ! -e "$XDG_DATA_HOME/icons/hicolor/scalable/apps/$id.portable.svg"
    for slot in "${slots[@]}"; do
        test ! -e "$XDG_DATA_HOME/icons/hicolor/$slot/apps/$id.portable.png"
    done
    test -x "$tmp/moved/bin/apk-shelf"
)
appimage=$(realpath ./*.AppImage)
(
    cd "$tmp"
    "$appimage" --appimage-extract >/dev/null
    check_metadata squashfs-root/usr/share
    check_icons squashfs-root/usr/share "$id"
    cmp "$pngs/512x512.png" squashfs-root/.DirIcon
)
flatpak install --user --bundle -y --noninteractive ./*.flatpak
flatpak_root=$(flatpak info --user --show-location "$id")
check_metadata "$flatpak_root/files/share"
gzip -cd "$flatpak_root/files/share/app-info/xmls/$id.xml.gz" > "$tmp/catalog.xml"
grep -q 'xml:lang="fr"' "$tmp/catalog.xml"
grep -q 'xml:lang="ja"' "$tmp/catalog.xml"
check_icons "$flatpak_root/files/share" "$id" flatpak
check_icons "$flatpak_root/export/share" "$id" flatpak
flatpak run com.smushytaco.apkshelf --version
export APK_SHELF_BIN="$RUNNER_TEMP/cli bin"
sh ./*.flatpak-cli.sh install-cli
"$APK_SHELF_BIN/apk-shelf" --version
sh ./*.flatpak-cli.sh uninstall-cli
test ! -e "$APK_SHELF_BIN/apk-shelf"
