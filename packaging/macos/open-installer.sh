#!/bin/sh
# Optional language override for a new Installer process. No global preferences are written.
set -eu
[ "$#" -eq 1 ] && [ -f "$1" ] || { printf '%s\n' "$0 APK-Shelf.pkg" >&2; exit 2; }
if [ -z "${SHELF_LANG:-}" ]; then
    exec /usr/bin/open -a Installer -- "$1"
fi
# Source-tree fallback. Use the generated helper to resolve all supported language names.
shelf_languages='("en")'
# INSTALLER_MESSAGES
case $1 in /*) pkg=$1 ;; *) pkg=$PWD/$1 ;; esac
exec /usr/bin/open -n -a Installer "$pkg" --args -AppleLanguages "$shelf_languages"
