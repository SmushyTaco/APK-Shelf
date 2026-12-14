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
failed=0
for dir in build/generated/installer/mac/*.lproj; do
    folder=${dir##*/}
    canonical=$(sed -n 's/^<html lang="\([^"]*\)".*/\1/p' "$dir/welcome.html")
    test -n "$canonical"
    installed="$expanded/Resources/$folder"
    if [ "$folder" = "$canonical.lproj" ]; then
        count=$((count + 1))
    elif [ ! -d "$installed" ]; then
        # productbuild can omit duplicate aliases. Require the exact same
        # resources in the original translation's directory in that case.
        echo "Checking omitted alias $folder against $canonical.lproj"
        installed="$expanded/Resources/$canonical.lproj"
    fi
    for file in Localizable.strings welcome.html conclusion.html; do
        cmp "$dir/$file" "$installed/$file" || failed=1
    done
    plutil -lint "$installed/Localizable.strings" || failed=1
done
test "$count" -ge 59
exit "$failed"
