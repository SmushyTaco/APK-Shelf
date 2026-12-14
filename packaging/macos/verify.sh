#!/bin/bash
# Verify the resources actually shipped by productbuild, after pkgutil --expand-full.
set -euo pipefail
expanded=$1
sh packaging/check-locales.sh
# productbuild keeps the fallback pages at the root and string tables in .lproj directories.
for file in welcome.html conclusion.html; do
    cmp "build/generated/installer/mac/en.lproj/$file" "$expanded/Resources/$file"
done
grep -q 'welcome.html' "$expanded/Distribution"
grep -q 'conclusion.html' "$expanded/Distribution"
sh -n build/distributions/*.pkg-language.sh
count=0
for dir in build/generated/installer/mac/*.lproj; do
    installed="$expanded/Resources/${dir##*/}"
    for file in Localizable.strings welcome.html conclusion.html; do
        cmp "$dir/$file" "$installed/$file"
    done
    plutil -lint "$installed/Localizable.strings"
    count=$((count + 1))
done
test "$count" -ge 59
