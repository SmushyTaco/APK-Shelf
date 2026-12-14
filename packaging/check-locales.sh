#!/bin/sh
# Run on either native builder from the repository root.
set -eu
generated=${1:-build/generated/installer}
script="$generated/preinstall.sh"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/usr/local/bin"
touch "$tmp/usr/local/bin/apk-shelf"
# Exercise the same conflict for each locale. This never touches the system command.
conflict() {
    if result=$(sh "$script" app temp "$tmp" 2>&1); then exit 1; fi
    test -n "$result"
    printf '%s' "$result"
}
unset LC_ALL LC_MESSAGES LANGUAGE SHELF_LANG
export LANG=en
check() {
    expected=$(SHELF_LANG="$1" conflict)
    actual=$(conflict)
    if [ "$expected" != "$actual" ]; then
        printf '%s\n' "Expected $1: $expected" "Received: $actual" >&2
        exit 1
    fi
}
for dir in "$generated"/mac/*.lproj; do
    tag=${dir##*/}
    tag=${tag%.lproj}
    canonical=$(sed -n 's/^<html lang="\([^"]*\)".*/\1/p' "$dir/welcome.html")
    test -n "$canonical"
    LANG="$tag.UTF-8" check "$canonical"
done
LANG=zh_HK.UTF-8 check zh-Hant
LANG=sr_RS.UTF-8@latin check sr-Latn
LANG=fa_IR.UTF-8@tehrani check fa-IR-x-tehrani
LANG=fr_CA.UTF-8 check fr
LANG=ar_EG.UTF-8 check arz
LANG=tl_PH.UTF-8 check fil
LANG=iw_IL.UTF-8 check he
LC_MESSAGES=ja_JP.UTF-8 LANG=de_DE.UTF-8 check ja
LC_ALL=C LANGUAGE=fr:de check en
LANGUAGE=xx:pt_BR:es check pt-BR
LANGUAGE=xx:yy LANG=de_DE check de
SHELF_LANG=xx LANG=es_ES check en
SHELF_LANG=sr-Latn-RS LC_ALL=C check sr-Latn
test "$(SHELF_LANG=fr conflict)" != "$(SHELF_LANG=ja conflict)"
printf '%s\n' 'Installer locale checks passed'
