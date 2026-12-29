#!/bin/bash
# Generated alongside the macOS packages. Run as the signed-in user.
set -euo pipefail
export PATH=/usr/bin:/bin:/usr/sbin:/sbin
unset CDPATH
system_app='/Applications/APK Shelf.app'
app=$system_app
system_bin=/usr/local/bin
data="$HOME/Library/Application Support/APK Shelf"
library=''
user_bin="$HOME/.local/bin"
extra_bin=''
dry=0
yes=0
purge=0
help=0
invalid=0
while (( $# )); do
    case "$1" in
        --help|-h) help=1 ;;
        --dry-run) dry=1 ;;
        --yes) yes=1 ;;
        --purge) purge=1 ;;
        --lang|--app|--bin|--library)
            if (( $# < 2 )) || [[ -z $2 || $2 == -* ]]; then invalid=1; break; fi
            case "$1" in
                --lang) SHELF_LANG=$2 ;;
                --app) app=$2 ;;
                --bin) extra_bin=$2 ;;
                --library) library=$2 ;;
            esac
            shift ;;
        *) invalid=1 ;;
    esac
    shift
done
# Source-tree fallback. Only the generated script can uninstall.
echo 'Run the generated APK Shelf uninstaller.' >&2
exit 2
# INSTALLER_MESSAGES
usage() {
    printf 'APK Shelf · %s\n' "$(shelf_message common.remove)"
    printf '  --dry-run       %s\n' "$(shelf_message uninstall.preview)"
    printf '  --yes           %s\n' "$(shelf_message cli.unattended)"
    printf '  --purge         %s: %s, %s, %s\n' "$(shelf_message common.remove)" \
        "$(shelf_message nav.settings)" "$(shelf_message profiles.savedProfiles)" "$(shelf_message profiles.appleKeychain)"
    printf '  --library DIR   %s (--purge)\n' "$(shelf_message settings.libraryFolder)"
    printf '  --app PATH      %s (%s)\n' "$(shelf_message common.application)" "$system_app"
    printf '  --bin DIR       apk-shelf (PATH)\n'
    printf '  --lang TAG      %s\n' "$(shelf_message settings.displayLanguage)"
}
if (( invalid )) || [[ -n $library && $purge == 0 ]]; then
    shelf_message cli.invalid >&2
    usage >&2
    exit 2
fi
if (( help )); then usage; exit 0; fi
library=${library:-$data}

fail() { printf '%s · %s\n' "$(shelf_message app.actionFailed)" "$1" >&2; exit 1; }
[[ $(uname -s) == Darwin ]] || fail macOS
(( EUID != 0 )) || fail 'sudo'
trap 'shelf_message app.actionFailed >&2' ERR

# Never follow redirected directories, even for a dangling final component.
check_path() {
    local p=$1
    [[ $p == /* && $p != / && $p != *[[:cntrl:]]* && $p != */ ]] || fail "$p"
    case "$p/" in *//*|*/../*|*/./*) fail "$p" ;; esac
    while [[ -n $p ]]; do
        [[ ! -L $p ]] || fail "$1"
        p=${p%/*}
    done
}
check_path "$HOME"
check_path "$app"
if [[ -n $extra_bin ]]; then check_path "$extra_bin"; fi
[[ $app == */'APK Shelf.app' ]] || fail "$app"
launcher="$app/Contents/MacOS/apk-shelf"
bundle_id=com.smushytaco.apkshelf
verify_app() {
    local plist="$app/Contents/Info.plist"
    check_path "$plist"
    check_path "$launcher"
    [[ -f $plist && -f $launcher && -x $launcher ]] || fail "$app"
    [[ $(plutil -extract CFBundleIdentifier raw -o - "$plist") == "$bundle_id" ]] || fail "$app"
}
verify_idle() {
    local processes
    verify_app
    processes=$(ps -ax -o comm=) || fail "$app"
    if [[ $processes == *"$app/Contents/MacOS/"* ]]; then
        shelf_message installer.busy >&2
        fail "$app"
    fi
}
needs_admin=0
remove_app=0
if [[ -e $app ]]; then
    verify_idle
    remove_app=1
    if [[ $app == "$system_app" && ( ! -w $app || ! -w /Applications ) ]]; then needs_admin=1; fi
fi

remove=$(shelf_message common.remove)
keep=$(shelf_message uninstall.keep)
apply=0
plan() { if (( ! apply )); then printf '%s · %s\n' "$1" "$2"; fi; }

# Only these fixed system paths and package identifiers may need administrator rights.
system_action() {
    if (( yes )); then sudo -n "$@"; else sudo "$@"; fi
}
receipts=()
if [[ $app == "$system_app" ]]; then
    installed=$(pkgutil --pkgs)
    for id in "$bundle_id.app" "$bundle_id.cli"; do
        if grep -Fxq "$id" <<< "$installed"; then
            receipts+=("$id")
            needs_admin=1
        fi
    done
fi

cli_link() {
    local bin=$1 link="$1/apk-shelf" marker="$1/.apk-shelf-cli-owner"
    [[ -e $link || -L $link || -e $marker || -L $marker ]] || return 0
    check_path "$bin"
    if [[ $bin == "$system_bin" ]]; then
        if [[ -L $link && $(readlink "$link") == "$launcher" ]]; then
            needs_admin=1
            plan "$remove" "$link"
            if (( apply )); then system_action /bin/rm "$link"; fi
        else
            plan "$keep" "$link"
        fi
        return
    fi
    if [[ -f $marker && ! -L $marker ]] && printf '%s' "$launcher" | cmp -s - "$marker"; then
        if [[ -L $link && $(readlink "$link") == "$launcher" ]]; then
            plan "$remove" "$link"
            if (( apply )); then rm "$link"; fi
        elif [[ -e $link || -L $link ]]; then
            plan "$keep" "$link"
            if [[ $bin == "$user_bin" ]]; then keep_shell=1; fi
            return
        fi
        plan "$remove" "$marker"
        if (( apply )); then rm "$marker"; fi
    else
        if [[ $bin == "$user_bin" ]]; then keep_shell=1; fi
        plan "$keep" "$link"
    fi
}

# Match Integration.kt's exact block, including the initial LF. Never source dotfiles.
shell_config() {
    local file=$1 line=$2 block original updated
    [[ -f $file && ! -L $file ]] || return 0
    check_path "$file"
    block=$'\n# >>> APK Shelf CLI >>>\n'"$line"$'\n# <<< APK Shelf CLI <<<\n'
    original=$(cat "$file" && printf .)
    original=${original%.}
    [[ $original == *"$block"* ]] || return 0
    updated=${original/"$block"/}
    [[ $(stat -f %l "$file") == 1 ]] || fail "$file"
    printf '%s' "$original" | cmp -s - "$file" || fail "$file"
    plan "$remove" "PATH · $file"
    if (( apply )); then
        if [[ $file == *.fish && -z $updated ]]; then
            rm "$file"
        else
            printf '%s' "$updated" > "$file"
        fi
    fi
}

integrations() {
    local keep_shell=0
    local line='case ":$PATH:" in *":$HOME/.local/bin:"*) ;; *) export PATH="$PATH:$HOME/.local/bin" ;; esac'
    if [[ $app == "$system_app" ]]; then cli_link "$system_bin"; fi
    if [[ -n $extra_bin && $extra_bin != "$user_bin" ]]; then
        [[ $extra_bin != "$system_bin" ]] || fail "$extra_bin"
        cli_link "$extra_bin"
    fi
    cli_link "$user_bin"
    if (( ! keep_shell )); then
        shell_config "$HOME/.bashrc" "$line"
        shell_config "$HOME/.zshrc" "$line"
        shell_config "$HOME/.config/fish/conf.d/apk-shelf.fish" 'fish_add_path --path --append "$HOME/.local/bin"'
    fi
}

# Only accept APK Shelf's schema and the exact component paths stored in
# Library.store(). Never remove a library root or a packages tree recursively.
db="$library/shelf.sqlite"
packages="$library/packages"
profiles="$library/profiles"
settings="$data/settings.properties"
manifest=''
library_present=0
read_manifest() {
    local side
    check_path "$db"
    check_path "$packages"
    for side in "$db-wal" "$db-shm" "$db-journal"; do
        [[ ! -e $side && ! -L $side ]] || fail "$side"
    done
    [[ -f $db && -d $packages ]] || fail "$db"
    sqlite3 -init /dev/null -batch -bail -readonly "$db" "
        SELECT release_id,device_id,languages FROM play_targets LIMIT 0;
        SELECT release_id,min_sdk,target_sdk,abis FROM release_specs LIMIT 0;
        SELECT pkg,developer FROM developers LIMIT 0;
        SELECT id || '/' || replace(fingerprint,char(10),char(10) || id || '/')
            FROM releases ORDER BY id;"
}
components() {
    local entry path folder
    local uuid='[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}'
    local file='(base\.apk|split_[A-Za-z0-9_.-]+\.apk|(main|patch)\.[0-9]+\.[A-Za-z0-9_.]+\.obb)'
    local pattern="^$uuid/$file [0-9a-f]{64}$"
    [[ -n $manifest ]] || return 0
    while IFS= read -r entry; do
        [[ $entry =~ $pattern ]] || fail "$db"
        path="$packages/${entry% *}"
        check_path "$path"
        [[ -e $path ]] || continue
        [[ -f $path ]] || fail "$path"
        if (( apply )); then
            rm "$path"
            folder=${path%/*}
            rmdir "$folder" 2>/dev/null || :
        fi
    done <<< "$manifest"
}
profile_files() {
    local file name header
    local valid='^[A-Za-z0-9][A-Za-z0-9 _-]{0,47}$'
    check_path "$profiles"
    check_path "$profiles/startup.txt"
    for file in "$profiles"/profile-*.shelf; do
        check_path "$file"
        [[ -f $file ]] || continue
        name=${file##*/profile-}
        name=${name%.shelf}
        [[ $name =~ $valid ]] || continue
        header=$(head -c 5 "$file")
        case $header in
            APKK1)
                # The app authenticates the encrypted profile before deleting
                # its own Keychain item. Never use a service-wide deletion.
                verify_app
                (( library_present )) || fail "$db"
                plan "$remove" "$(shelf_message profiles.appleKeychain) · $name"
                if (( apply )); then
                    APK_SHELF_HOME="$data" "$launcher" profile-delete --home "$library" \
                        --non-interactive --yes --lang "$shelf_lang" -- "$name" >/dev/null
                fi ;;
            APKS1|APKS2|APKW1)
                if (( apply )); then rm "$file"; fi ;;
            *) plan "$keep" "$file"; continue ;;
        esac
        plan "$remove" "$file"
    done
    file="$profiles/startup.txt"
    if [[ -f $file ]] && [[ $(cat "$file") =~ $valid ]]; then
        plan "$remove" "$file"
        if (( apply )); then rm "$file"; fi
    fi
}
preferences() {
    check_path "$settings"
    if [[ -f $settings ]]; then
        [[ $(head -n 1 "$settings") == '#APK Shelf' ]] || fail "$settings"
        plan "$remove" "$settings"
        if (( apply )); then rm "$settings"; fi
    fi
}
if (( dry )); then shelf_message uninstall.preview; fi
if (( remove_app )); then plan "$remove" "$app"; fi
for id in ${receipts[@]+"${receipts[@]}"}; do plan "$remove" "$id"; done
integrations
if (( purge )); then
    check_path "$library"
    if [[ -e $db || -L $db || $library != "$data" ]]; then
        manifest=$(read_manifest)
        library_present=1
        components
    fi
    preferences
    profile_files
else
    plan "$keep" "$data"
fi
if (( library_present )); then
    if (( yes )); then
        plan "$keep" "$db + $packages"
    else
        plan "$(shelf_message shelf.removeFromShelf)" "$db + $packages"
        shelf_message shelf.thisDeletesTheArchivedFiles
    fi
fi
if (( dry )); then exit 0; fi

delete_library=0
if (( ! yes )); then
    printf '%s APK Shelf? [%s/%s] (y/N) ' "$remove" "$(shelf_message cli.yes)" "$(shelf_message cli.no)"
    answer=''
    if ! IFS= read -r answer || [[ $answer != [yY] && $answer != yes && $answer != "$(shelf_message cli.yes)" ]]; then
        shelf_message common.cancelled
        exit 1
    fi
    if (( library_present )); then
        printf '%s · %s · %s ' "$library" "$(shelf_message shelf.thisDeletesTheArchivedFiles)" "$(shelf_message uninstall.confirm)"
        if IFS= read -r answer && [[ $answer == DELETE ]]; then
            delete_library=1
        else
            plan "$keep" "$db + $packages"
        fi
    fi
fi

# Check authorization before touching user data, especially for unattended runs.
if (( needs_admin )); then system_action -v; fi
# The app could have been opened while waiting for confirmation or authorization.
if (( remove_app )); then verify_idle; fi
apply=1
if (( purge )); then
    profile_files
    if (( delete_library )); then
        current=$(read_manifest)
        [[ $current == "$manifest" ]] || fail "$db"
        components
        rm "$db"
        rmdir "$packages" 2>/dev/null || :
    fi
    preferences
    rmdir "$profiles" "$data" 2>/dev/null || :
fi
integrations
if (( remove_app )); then
    verify_idle
    if [[ $app == "$system_app" && ( ! -w $app || ! -w /Applications ) ]]; then
        system_action /bin/rm -R "$system_app"
    else
        rm -R "$app"
    fi
fi
for id in ${receipts[@]+"${receipts[@]}"}; do
    system_action /usr/sbin/pkgutil --forget "$id" >/dev/null
done
shelf_message installer.finished
