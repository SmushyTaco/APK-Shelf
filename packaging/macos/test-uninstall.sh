#!/bin/bash
# Exercise a copy of the packaged script in a disposable tree. Do not install
# anything, touch the host receipt database or give the test process privileges.
set -euo pipefail
script=$1
bash -n "$script"
work=$(mktemp -d)
work=$(cd "$work" && pwd -P)
trap 'rm -rf "$work"' EXIT
export HOME="$work/test home" FIXTURE="$work"
unset SHELF_LANG LANGUAGE
export LC_ALL=C
app="$work/Applications/APK Shelf.app"
bin="$work/bin"
launcher="$app/Contents/MacOS/apk-shelf"
userbin="$HOME/.local/bin"
data="$HOME/Library/Application Support/APK Shelf"
profile="$data/profiles/profile-My account.shelf"
package="$data/packages/8f35f7d0-bb2a-46b4-b126-32fda26df888"
db="$data/shelf.sqlite"
test_script="$work/uninstall.sh"

# Replace only the OS boundary. The distribution has no test-root switches.
cat > "$test_script" <<'FIXTURE'
uname() { echo Darwin; }
ps() {
    echo /sbin/launchd
    if [[ -f $FIXTURE/running ]]; then echo "$FIXTURE/Applications/APK Shelf.app/Contents/MacOS/apk-shelf"; fi
}
plutil() { cat "$6"; }
pkgutil() {
    [[ $1 == --pkgs ]] || exit 42
    cat "$FIXTURE/receipts"
}
sudo() {
    if [[ $1 == -n ]]; then shift; fi
    if [[ $1 == -v ]]; then
        if [[ -f $FIXTURE/launch-on-auth ]]; then touch "$FIXTURE/running"; fi
        [[ ! -e $FIXTURE/deny-admin ]]
        return
    fi
    case "$1 $2" in
        "/bin/rm $FIXTURE/bin/apk-shelf") rm "$2" ;;
        "/bin/rm -R") [[ $3 == "$FIXTURE/Applications/APK Shelf.app" ]] && rm -R "$3" ;;
        '/usr/sbin/pkgutil --forget')
            echo "$3" >> "$FIXTURE/forgotten"
            grep -Fvx "$3" "$FIXTURE/receipts" > "$FIXTURE/remaining"
            mv "$FIXTURE/remaining" "$FIXTURE/receipts" ;;
        *) exit 43 ;;
    esac
}
FIXTURE
if [[ $(uname -s) != Darwin ]]; then
    echo 'stat() { command stat -c %h "$3"; }' >> "$test_script"
fi
if [[ $(uname -s) == MSYS* ]]; then
    echo 'sqlite3() { /ucrt64/bin/sqlite3 "$@" | tr -d "\\r"; }' >> "$test_script"
fi
sed -e 's|^system_app=.*|system_app="$FIXTURE/Applications/APK Shelf.app"|' \
    -e 's|^system_bin=.*|system_bin="$FIXTURE/bin"|' "$script" >> "$test_script"
grep -Fqx 'system_app="$FIXTURE/Applications/APK Shelf.app"' "$test_script"
grep -Fqx 'system_bin="$FIXTURE/bin"' "$test_script"
run() { bash "$test_script" "$@"; }
reject() {
    if run "$@" > "$work/out" 2>&1; then
        echo "Unexpected success: $*" >&2
        exit 1
    fi
}
make_app() {
    mkdir -p "$app/Contents/MacOS"
    echo com.smushytaco.apkshelf > "$app/Contents/Info.plist"
    cat > "$launcher" <<'CLI'
#!/bin/bash
set -eu
[[ $1 == profile-delete && $2 == --home && $3 == "$HOME/Library/Application Support/APK Shelf" &&
   $4 == --non-interactive && $5 == --yes && $6 == --lang && $8 == -- && $9 == 'My account' ]] || exit 44
[[ -f "$FIXTURE/allow-profile-delete" ]] || exit 45
rm "$3/profiles/profile-$9.shelf"
CLI
    chmod +x "$launcher"
}
make_app
mkdir -p "$bin" "$userbin" "$HOME/.config/fish/conf.d" "$package" "$data/profiles"
printf '%s\n' com.smushytaco.apkshelf.app com.smushytaco.apkshelf.cli com.example.other > "$work/receipts"
ln -s "$launcher" "$bin/apk-shelf"
ln -s "$launcher" "$userbin/apk-shelf"
printf %s "$launcher" > "$userbin/.apk-shelf-cli-owner"
printf 'export KEEP=this' > "$work/original"
cp "$work/original" "$HOME/.zshrc"
cat >> "$HOME/.zshrc" <<'BLOCK'

# >>> APK Shelf CLI >>>
case ":$PATH:" in *":$HOME/.local/bin:"*) ;; *) export PATH="$PATH:$HOME/.local/bin" ;; esac
# <<< APK Shelf CLI <<<
BLOCK
sed 's/export PATH=/export USER_EDIT=/' "$HOME/.zshrc" > "$HOME/.bashrc"
cp "$HOME/.bashrc" "$work/edited"
cat > "$HOME/.config/fish/conf.d/apk-shelf.fish" <<'BLOCK'

# >>> APK Shelf CLI >>>
fish_add_path --path --append "$HOME/.local/bin"
# <<< APK Shelf CLI <<<
BLOCK
echo '#APK Shelf' > "$data/settings.properties"
echo APKK1 > "$profile"
echo APKS2 > "$data/profiles/profile-Password.shelf"
echo unrelated > "$data/profiles/profile-Unknown.shelf"
echo 'My account' > "$data/profiles/startup.txt"
echo 'my file' > "$package/notes.txt"
touch "$package/base.apk" "$package/split_en.apk" "$data/unrelated"
sqlite3 "$db" "
    CREATE TABLE releases(id TEXT, fingerprint TEXT);
    CREATE TABLE release_specs(release_id, min_sdk, target_sdk, abis);
    CREATE TABLE developers(pkg, developer);
    CREATE TABLE play_targets(release_id, device_id, languages);
    INSERT INTO releases VALUES ('${package##*/}', 'base.apk ' || lower(hex(zeroblob(32))) ||
        char(10) || 'split_en.apk ' || lower(hex(zeroblob(32))));"

reject --unknown
reject --library "$data/.."
reject --app /
reject --bin
reject --bin /
reject --yes --app "$work/unrelated.app"
echo com.example.other > "$app/Contents/Info.plist"
reject --yes
make_app
ln -s "$app" "$work/APK Shelf.app"
reject --app "$work/APK Shelf.app" --yes
run --dry-run --purge --lang es > "$work/out"
grep -Fq 'Solo vista previa' "$work/out"
grep -Fq 'My account' "$work/out"
grep -Fq "$db" "$work/out"
reject --purge <<< n
reject --purge </dev/null
[[ -x $launcher && -f $profile && -L $bin/apk-shelf && ! -e $work/forgotten ]]
[[ -f $data/settings.properties && -f $package/base.apk && -L $userbin/apk-shelf ]]
# An unavailable Keychain must leave the profile and the app available for retry.
reject --yes --purge
[[ -f $profile && -x $launcher && ! -e $work/forgotten ]]
touch "$work/deny-admin"
reject --yes
[[ -x $launcher && -L $userbin/apk-shelf && ! -e $work/forgotten ]]
rm "$work/deny-admin"
touch "$work/launch-on-auth"
reject --yes --purge
[[ -f $work/running && -f $data/settings.properties && -L $bin/apk-shelf && -x $launcher ]]
reject --yes
rm "$work/launch-on-auth" "$work/running"

run --yes
[[ ! -d $app && ! -L $bin/apk-shelf && ! -L $userbin/apk-shelf && ! -e $userbin/.apk-shelf-cli-owner ]]
cmp "$work/original" "$HOME/.zshrc"
cmp "$work/edited" "$HOME/.bashrc"
[[ ! -e $HOME/.config/fish/conf.d/apk-shelf.fish ]]
[[ -f $profile && -f $data/settings.properties && -f $package/base.apk ]]
[[ $(cat "$work/receipts") == com.example.other && $(wc -l < "$work/forgotten") -eq 2 ]]
run --yes
[[ $(wc -l < "$work/forgotten") -eq 2 ]]
make_app
ln -s "$work/other" "$bin/apk-shelf"
ln -s "$launcher" "$userbin/apk-shelf"
echo wrong > "$userbin/.apk-shelf-cli-owner"
touch "$work/allow-profile-delete"
run --yes --purge <<< DELETE
[[ -L $bin/apk-shelf && -L $userbin/apk-shelf && -f $userbin/.apk-shelf-cli-owner ]]
[[ ! -f $profile && ! -f $data/settings.properties && ! -f $data/profiles/startup.txt ]]
[[ ! -f $data/profiles/profile-Password.shelf && -f $data/profiles/profile-Unknown.shelf ]]
[[ -f $db && -f $package/base.apk ]]

make_app
mv "$package" "$work/outside"
ln -s "$work/outside" "$package"
reject --purge <<< $'y\nDELETE'
[[ -f $work/outside/base.apk && -x $launcher ]]
rm "$package"
mv "$work/outside" "$package"
run --purge <<< $'y\nno'
[[ -f $db && -f $package/base.apk ]]
run --purge <<< $'y\nDELETE'
[[ ! -e $db && ! -e $package/base.apk && ! -e $package/split_en.apk ]]
[[ -f $data/unrelated && -f $package/notes.txt ]]
custom="$work/custom library"
mkdir -p "$custom/packages"
touch "$custom/keep.txt"
sqlite3 "$custom/shelf.sqlite" 'CREATE TABLE personal(notes);'
reject --purge --library "$custom" <<< $'y\nDELETE'
[[ -f $custom/shelf.sqlite && -f $custom/keep.txt ]]
echo 'Uninstaller fixture checks passed'
