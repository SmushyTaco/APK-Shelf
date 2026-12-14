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
# productbuild may keep only an alias (e.g. sr instead of sr-Cyrl).
# Compare every retained copy with the catalog and require one per translation.
set -f
while read -r canonical aliases; do
    dir="build/generated/installer/mac/$canonical.lproj"
    found=0
    # The generated aliases are space-separated BCP 47 tags.
    # shellcheck disable=SC2086
    for name in "$canonical" $aliases; do
        installed="$expanded/Resources/$name.lproj"
        [ -d "$installed" ] || continue
        found=1
        for file in Localizable.strings welcome.html conclusion.html; do
            cmp "$dir/$file" "$installed/$file" || failed=1
        done
        plutil -lint "$installed/Localizable.strings" || failed=1
    done
    if [ "$found" = 1 ]; then
        count=$((count + 1))
    else
        echo "Missing installer translation: $canonical (aliases: ${aliases:-none})" >&2
        failed=1
    fi
done < build/generated/installer/mac-locales.txt
echo "Found $count installer translations"
test "$count" -ge 59
exit "$failed"
