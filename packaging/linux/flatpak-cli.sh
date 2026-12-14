#!/bin/sh
# Run on the host. Flatpak applications have no access to the host's /usr/bin.
set -eu
# Source-tree fallback. Packaging replaces this function with the translated messages.
shelf_message() { printf '%s\n' "$1  ${2:-}" ; }
# INSTALLER_MESSAGES
bin=${APK_SHELF_BIN:-"$HOME/.local/bin"}
dest="$bin/apk-shelf"
wrapper() {
    printf '%s\n' '#!/bin/sh' '# APK Shelf Flatpak launcher' 'exec flatpak run com.smushytaco.apkshelf "$@"'
}
case ${1:-} in
    install-cli)
        mkdir -p "$bin"
        if [ -L "$dest" ] || [ -e "$dest" ]; then
            if [ ! -L "$dest" ] && [ -f "$dest" ] && wrapper | cmp -s - "$dest"; then exit 0; fi
            shelf_message cli.existing "$dest" >&2
            exit 1
        fi
        (set -C; wrapper > "$dest")
        chmod 755 "$dest"
        shelf_message cli.addPath "$bin"
        ;;
    uninstall-cli)
        [ ! -L "$dest" ] || exit 1
        [ -e "$dest" ] || exit 0
        [ -f "$dest" ] && wrapper | cmp -s - "$dest" || exit 1
        rm "$dest"
        ;;
    *) printf '%s\n' "$0 install-cli|uninstall-cli" >&2; exit 2 ;;
esac
