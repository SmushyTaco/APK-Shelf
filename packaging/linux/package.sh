#!/usr/bin/env bash
# Every format uses the same jpackage image and desktop icon theme.
set -euo pipefail
format=$1 image=$2 pngs=$3 svg=$4 output=$5 version=$6
resources=$7/linux
id=com.smushytaco.apkshelf
mkdir -p "$(dirname "$output")"
# RPM expands build paths into shell snippets, so use a private path without spaces.
parent=$(dirname "$output")
if [[ $format == rpm ]]; then parent=/tmp; fi
tmp=$(mktemp -d "$parent/apk-shelf.XXXXXXXX")
trap 'rm -rf -- "$tmp"' EXIT
case "$format" in
  tar.gz)
    app="$tmp/apk-shelf"
    prefix="$app"
    cp -a "$image" "$app"
    install -m755 "$7/install-desktop.sh" "$app/"
    ;;
  deb|rpm)
    app="$tmp/root"
    prefix="$app/usr"
    mkdir -p "$app/opt" "$prefix/bin"
    cp -a "$image" "$app/opt/apk-shelf"
    ln -s /opt/apk-shelf/bin/apk-shelf "$prefix/bin/apk-shelf"
    ;;
  AppImage)
    app="$tmp/APK-Shelf.AppDir"
    prefix="$app/usr"
    ;;
  flatpak)
    app="$tmp/flatpak"
    prefix="$app/files"
    runtime=org.freedesktop.Platform
    branch=25.08
    flatpak build-init "$app" "$id" org.freedesktop.Sdk "$runtime" "$branch"
    ;;
  *) echo "Unknown format $format" >&2; exit 1 ;;
esac

if [[ $format == AppImage || $format == flatpak ]]; then
    mkdir -p "$prefix/bin" "$prefix/lib"
    cp -a "$image" "$prefix/lib/apk-shelf"
    cat > "$prefix/bin/apk-shelf" <<'SH'
#!/bin/sh
exec "$(dirname "$0")/../lib/apk-shelf/bin/apk-shelf" "$@"
SH
    chmod +x "$prefix/bin/apk-shelf"
    "$prefix/bin/apk-shelf" --version
fi

mkdir -p "$prefix/share/applications"
for slot in 32x32 48x48 64x64 128x128 256x256 512x512 512x512@2; do
    # Flatpak checks physical pixel dimensions even in a double-density slot.
    if [[ $format == flatpak && $slot == 512x512@2 ]]; then continue; fi
    install -Dm644 "$pngs/$slot.png" "$prefix/share/icons/hicolor/$slot/apps/$id.png"
done
install -Dm644 "$svg" "$prefix/share/icons/hicolor/scalable/apps/$id.svg"
install -Dm644 "$resources/$id.desktop" "$prefix/share/applications/$id.desktop"
install -Dm644 "$resources/$id.metainfo.xml" "$prefix/share/metainfo/$id.metainfo.xml"

if command -v desktop-file-validate >/dev/null; then
    desktop-file-validate "$prefix/share/applications/$id.desktop"
fi
if [[ $format == tar.gz ]]; then
    tar -C "$tmp" -czf "$tmp/archive.tar.gz" apk-shelf
    mv "$tmp/archive.tar.gz" "$output"
elif [[ $format == deb ]]; then
    mkdir "$app/DEBIAN"
    cat > "$app/DEBIAN/control" <<EOF
Package: apk-shelf
Version: $version-1
Section: utils
Priority: optional
Architecture: $(dpkg --print-architecture)
Maintainer: SmushyTaco
Installed-Size: $(du -sk "$app" | cut -f1)
Depends: libc6, libgtk-3-0 | libgtk-3-0t64, libstdc++6, libasound2 | libasound2t64, libxtst6, libxi6, libxrender1, libfreetype6, libfontconfig1, zlib1g
Recommends: libsecret-1-0
EOF
    cat "$resources/description" >> "$app/DEBIAN/control"
    dpkg-deb --root-owner-group --build "$app" "$tmp/apk-shelf.deb"
    mv "$tmp/apk-shelf.deb" "$output"
elif [[ $format == rpm ]]; then
    export APK_SHELF_ROOT="$app"
    rpmbuild -bb --define "_topdir $tmp/rpm" --define "app_version $version" "$resources/apk-shelf.spec"
    set -- "$tmp"/rpm/RPMS/*/apk-shelf-*.rpm
    [[ $# == 1 && -f $1 ]]
    mv "$1" "$output"
elif [[ $format == AppImage ]]; then
    cp "$prefix/share/applications/$id.desktop" "$app/"
    cp "$pngs/512x512.png" "$app/$id.png"
    ln -s "$id.png" "$app/.DirIcon"
    cat > "$app/AppRun" <<'SH'
#!/bin/sh
exec "$(dirname "$0")/usr/bin/apk-shelf" "$@"
SH
    chmod +x "$app/AppRun"
    export ARCH
    ARCH=$(uname -m)
    case "$ARCH" in
        x86_64) hash=ed4ce84f0d9caff66f50bcca6ff6f35aae54ce8135408b3fa33abfc3cb384eb0 ;;
        aarch64) hash=f0837e7448a0c1e4e650a93bb3e85802546e60654ef287576f46c71c126a9158 ;;
        *) exit 1 ;;
    esac
    tool="$tmp/appimagetool"
    if [[ -n ${APPIMAGETOOL:-} ]]; then
        cp "$APPIMAGETOOL" "$tool"
    else
        curl --fail --location --retry 3 "https://github.com/AppImage/appimagetool/releases/download/1.9.1/appimagetool-$ARCH.AppImage" -o "$tool"
    fi
    echo "$hash  $tool" | sha256sum -c -
    chmod +x "$tool"
    # Reuse the verified tool's own native type-2 runtime instead of fetching a rolling binary.
    offset=$("$tool" --appimage-offset)
    [[ $offset =~ ^[0-9]+$ && $offset -gt 0 ]]
    head -c "$offset" "$tool" > "$tmp/runtime"
    "$tool" --appimage-extract-and-run --runtime-file "$tmp/runtime" "$app" "$tmp/APK-Shelf.AppImage"
    chmod +x "$tmp/APK-Shelf.AppImage"
    "$tmp/APK-Shelf.AppImage" --appimage-extract-and-run --version
    mv "$tmp/APK-Shelf.AppImage" "$output"
else
    # A single-file Flatpak needs a composed catalog as well as the source MetaInfo.
    appstreamcli compose --prefix=/ --origin="$id" --result-root="$prefix" \
        --data-dir="$prefix/share/app-info/xmls" --icons-dir="$prefix/share/app-info/icons/flatpak" \
        --components="$id" "$prefix"
    test -s "$prefix/share/app-info/xmls/$id.xml.gz"
    # Keep the sandbox narrow. Device access and extra library paths are opt-in.
    flatpak build-finish --command=apk-shelf --share=network --share=ipc --socket=x11 --device=dri \
        --filesystem=xdg-download --filesystem='~/Android/Sdk/platform-tools:ro' "$app"
    flatpak build-export "$tmp/repo" "$app" stable
    flatpak build-bundle --runtime-repo=https://flathub.org/repo/flathub.flatpakrepo \
        "$tmp/repo" "$tmp/apk-shelf.flatpak" "$id" stable
    mv "$tmp/apk-shelf.flatpak" "$output"
fi
