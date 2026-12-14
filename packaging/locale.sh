# Resolve once, without changing the caller's locale or executing its contents.
shelf_locale() {
    locale_name=${LC_ALL:-${LC_MESSAGES:-${LANG:-en}}}
    case "$locale_name" in
        C|POSIX) choices=en ;;
        *) choices=${LANGUAGE:-}:$locale_name ;;
    esac
    choices=${SHELF_LANG:-$choices}
    while [ -n "$choices" ]; do
        candidate=${choices%%:*}
        case $choices in *:*) choices=${choices#*:} ;; *) choices='' ;; esac
        case $candidate in
            *@*) base=${candidate%%@*}; candidate="${base%%.*}@${candidate#*@}" ;;
            *) candidate=${candidate%%.*} ;;
        esac
        candidate=$(printf '%s' "$candidate" | LC_ALL=C tr 'A-Z_' 'a-z-')
        case "$candidate" in
            # LANGUAGE_CASES
        esac
    done
    printf '%s' en
}
# shellcheck disable=SC2034
shelf_lang=$(shelf_locale)
