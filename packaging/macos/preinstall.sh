#!/bin/sh
set -eu
# Source-tree fallback. Packaging replaces this function with the translated messages.
shelf_message() { printf '%s\n' "$1  ${2:-}" ; }
# INSTALLER_MESSAGES
# Refuse to overwrite an unrelated command, including a dangling symlink.
link="${3%/}/usr/local/bin/apk-shelf"
if [ -e "$link" ] || [ -L "$link" ]; then
    [ -L "$link" ] && [ "$(readlink "$link")" = "/Applications/APK Shelf.app/Contents/MacOS/apk-shelf" ] && exit 0
    shelf_message cli.existing "$link" >&2
    exit 1
fi
