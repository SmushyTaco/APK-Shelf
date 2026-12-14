#!/bin/sh
# Optional integration for the extracted tarball. Never write into /usr or the app tree.
set -eu
# Source-tree fallback. Packaging replaces this function with the translated messages.
shelf_message() { printf '%s\n' "$1  ${2:-}" ; }
# INSTALLER_MESSAGES
app=$(cd -- "$(dirname -- "$0")" && pwd -P)
data=${XDG_DATA_HOME:-}
case $data in /*) ;; *) data="$HOME/.local/share" ;; esac
id=com.smushytaco.apkshelf
# A distinct desktop ID keeps this independent of a system package or Flatpak.
portable=$id.portable
entry="$data/applications/$portable.desktop"
icons="$data/icons/hicolor"
svg="$icons/scalable/apps/$portable.svg"
slots="32x32 48x48 64x64 128x128 256x256 512x512 512x512@2"
case "$*" in
    --remove)
        rm -f -- "$entry" "$svg"
        for slot in $slots; do
            rm -f -- "$icons/$slot/apps/$portable.png"
        done
        ;;
    "")
        exe="$app/bin/apk-shelf"
        [ -x "$exe" ] || { shelf_message app.apkShelfCouldntOpen "$exe" >&2; exit 1; }
        # Exec is parsed by the desktop entry reader, then as a quoted argument.
        # Literal percent signs also need escaping to avoid field expansion.
        case $exe in *[[:cntrl:]]*) shelf_message cli.invalidPath >&2; exit 1 ;; esac
        quoted=$(printf '%s\n' "$exe" | sed -e 's/[\\`"$]/\\&/g' -e 's/\\/\\\\/g' -e 's/%/%%/g')
        source_icons="$app/share/icons/hicolor"
        install -Dm644 "$source_icons/scalable/apps/$id.svg" "$svg"
        for slot in $slots; do
            install -Dm644 "$source_icons/$slot/apps/$id.png" "$icons/$slot/apps/$portable.png"
        done
        mkdir -p -- "$data/applications"
        tmp=$(mktemp "$data/applications/.$portable.XXXXXXXX")
        trap 'rm -f -- "$tmp"' EXIT
        while IFS= read -r line; do
            case $line in
                Exec=*) printf 'Exec="%s"\n' "$quoted" ;;
                Icon=*) printf 'Icon=%s\n' "$portable" ;;
                *) printf '%s\n' "$line" ;;
            esac
        done < "$app/share/applications/$id.desktop" > "$tmp"
        chmod 644 "$tmp"
        mv -f -- "$tmp" "$entry"
        ;;
    *) printf '%s\n' "$0 [--remove]" >&2; exit 2 ;;
esac

# The theme root timestamp signals icon changes even when no cache tool is installed.
if [ -d "$icons" ]; then touch -- "$icons"; fi
if command -v update-desktop-database >/dev/null && [ -d "$data/applications" ]; then
    update-desktop-database "$data/applications" || true
fi
