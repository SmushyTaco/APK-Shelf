#!/bin/sh
# Run on either native builder from the repository root.
set -eu
generated=${1:-build/generated/installer}
script="$generated/preinstall.sh"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/usr/local/bin"
touch "$tmp/usr/local/bin/apk-shelf"
# Pass locale overrides directly to the child. Shells differ in how temporary
# assignments on functions propagate through nested command substitutions.
conflict() {
    if result=$(env "$@" sh "$script" app temp "$tmp" 2>&1); then
        echo "Expected the installer to reject an existing command" >&2
        exit 1
    else
        status=$?
    fi
    if [ "$status" -ne 1 ] || [ -z "$result" ]; then
        printf 'Installer conflict check failed (%s): %s\n' "$status" "$result" >&2
        exit 1
    fi
    printf '%s' "$result"
}
unset LC_ALL LC_MESSAGES LANGUAGE SHELF_LANG
export LANG=en
check() {
    locale_tag=$1
    shift
    expected=$(conflict "SHELF_LANG=$locale_tag")
    actual=$(conflict "$@")
    if [ "$expected" != "$actual" ]; then
        printf '%s\n' "Locale inputs: $*" "Expected $locale_tag: $expected" "Received: $actual" >&2
        exit 1
    fi
}
for dir in "$generated"/mac/*.lproj; do
    tag=${dir##*/}
    tag=${tag%.lproj}
    canonical=$(sed -n 's/^<html lang="\([^"]*\)".*/\1/p' "$dir/welcome.html")
    test -n "$canonical"
    check "$canonical" "LANG=$tag.UTF-8"
done
check zh-Hant LANG=zh_HK.UTF-8
check sr-Latn LANG=sr_RS.UTF-8@latin
check fa-IR-x-tehrani LANG=fa_IR.UTF-8@tehrani
check fr LANG=fr_CA.UTF-8
check arz LANG=ar_EG.UTF-8
check fil LANG=tl_PH.UTF-8
check he LANG=iw_IL.UTF-8
check ja LC_MESSAGES=ja_JP.UTF-8 LANG=de_DE.UTF-8
check en LC_ALL=C LANGUAGE=fr:de
check pt-BR LANGUAGE=xx:pt_BR:es
check de LANGUAGE=xx:yy LANG=de_DE
check en SHELF_LANG=xx LANG=es_ES
check sr-Latn SHELF_LANG=sr-Latn-RS LC_ALL=C
test "$(conflict SHELF_LANG=fr)" != "$(conflict SHELF_LANG=ja)"
printf '%s\n' 'Installer locale checks passed'
