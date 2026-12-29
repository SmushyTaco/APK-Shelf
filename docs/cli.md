# Command-line reference

[APK Shelf](../README.md) / Command-line reference

[Setup](#cli-installation-and-removal) · [Shell](#interactive-shell) · [My shelf](#my-shelf) · [Play](#play-and-downloads) · [Queues](#controlling-a-running-queue) · [Profiles](#accounts-and-preferences) · [Devices](#android-devices-and-sharing) · [JSON and exit codes](#scripts-and-shell-completion)

Run `apk-shelf --help` for the command list and `apk-shelf help download` for a specific workflow. Use the release IDs from `list` for archived files and Android package names for Google Play. Square brackets in help indicate optional arguments. Options accept either `--name value` or `--name=value`. Use `--` before positional values that start with a dash.

Replace `ID` with a release ID from `apk-shelf list` and `SERIAL` with a device serial from `apk-shelf devices`. The examples are independent. Run only the commands you intend to use.

## CLI installation and removal

See [Windows installer language](languages.md#windows-installer-language), [macOS installer language](languages.md#macos-installer-language) and [Linux installer language](languages.md#linux-installer-language) for language detection and overrides.

The command is included in every app. PATH integration makes it available by name from a terminal. Keep the portable application at a stable location and run `uninstall-cli` before moving it.

| Package | PATH setup |
| --- | --- |
| Windows MSI | Select **Add apk-shelf to PATH** in the installer, or pass `ADD_TO_PATH=1` to `msiexec /i`. The installer owns that entry. |
| Windows ZIP | In the extracted folder run `.\apk-shelf.exe install-cli`. Open a new terminal. Run `.\apk-shelf.exe uninstall-cli` to remove the per-user entry. |
| macOS PKG | Open **Customize** and select the optional command-line component. It installs a link at `/usr/local/bin/apk-shelf`. The app installs into `/Applications`. |
| macOS DMG or ZIP | Copy the app to Applications and run `"/Applications/APK Shelf.app/Contents/MacOS/apk-shelf" install-cli --shell zsh`. |
| Linux DEB or RPM | The package manager installs and removes `/usr/bin/apk-shelf`. |
| Linux tar.gz | Run `./apk-shelf/bin/apk-shelf install-cli --shell bash` from the extraction directory. |
| Linux AppImage | Run `./YourFile.AppImage install-cli --shell bash` after making it executable. The link points to the AppImage itself. |
| Linux Flatpak | On the host, run `sh APK-Shelf-<version>-linux-<cpu>.flatpak-cli.sh install-cli` with the actual helper filename. Use `uninstall-cli` with the same script for removal. The wrapper runs `flatpak run com.smushytaco.apkshelf` and forwards arguments. Sandbox restrictions still apply. |

On macOS and Linux, `install-cli` creates a link in `~/.local/bin`. Add `--shell bash`, `--shell zsh` or `--shell fish` to explicitly add that directory to the shell’s startup configuration. This edits `~/.bashrc`, `~/.zshrc` or `~/.config/fish/conf.d/apk-shelf.fish`. Use the same option with `uninstall-cli` to remove the managed block. Alternatively choose a directory already on PATH with `--bin DIR`. The Flatpak helper uses `~/.local/bin` or the host's `APK_SHELF_BIN` override. It leaves shell configuration alone.

The per-user removal command leaves installer-managed entries alone. In Windows, uninstall the MSI to remove its entry. For a full [macOS uninstall](desktop.md#uninstall-on-macos), use the generated `.uninstall.sh` script. It checks the system-wide PKG link, package receipts, user link and managed shell blocks. Pass the same `--bin DIR` if you installed a link in a custom directory. Linux opens the GUI when launched without arguments. Both desktop and console launchers accept commands.

## Interactive shell

Start `apk-shelf shell` and enter commands without the executable name. Use `help` for a list, `help COMMAND` for details and `exit` or `quit` to leave. For example, run these inside the shell.

```text
session --guest --device-profile px_tablet --languages en-US,fr-FR
session
list --query "music player"
updates
list --updates available
list --updates current --refresh
exit
```

Use `session --profile NAME` or `session --sign-in aas` or `session --sign-in access` to switch accounts. The shell reuses a successful sign-in even if you decline to save it. `session` shows the email, saved profile if any, device and languages. `session --guest` drops the active account. The shell keeps no history file. Enter credentials only at the hidden prompts. Unsaved sessions end when the process exits.

A full `updates` check or a filtered `list --updates` populates the shell’s update cache. Use `--refresh` with the filter for a fresh check after external changes. Switching libraries, accounts or targets clears the cache, as do imports, removals and downloads. Checks for a subset of packages or devices do not replace the full cache.

Single or double quotes group arguments. Double the enclosing quote to include it literally. Backslashes are literal, including in Windows paths. The shell does not expand variables or execute OS commands. `--home` and `--lang` on the shell set defaults for its commands. In an interactive download queue, `quit` drains the queue and returns to the shell.

For automation, pipe one command per line to `apk-shelf --json shell`. Each nonempty command produces a UTF-8 JSON line, except the exit commands. Commands continue after errors. The process returns the most recent nonzero exit code, or zero if all succeeded. Prompting is disabled. Destructive commands still require their own `--yes`.

## My shelf

```sh
apk-shelf import app.apk split_en.apk
apk-shelf stats
apk-shelf list --query music --type split --arch arm64-v8a
apk-shelf list --device px_9a --collection Music --min-sdk 26 --target-sdk 35
apk-shelf list --developer "Example" --updates available
apk-shelf show ID --permission INTERNET
apk-shelf inspect app.apk
apk-shelf contents ID --query assets/
apk-shelf extract ID default AndroidManifest.xml assets/logo.png
apk-shelf versions org.example.app
apk-shelf export ID1 ID2 default --xapk
apk-shelf collection ID1 ID2 "Travel"
apk-shelf remove ID1 ID2 --yes
```

- `--home DIR` overrides the library and profile location for this invocation. `APK_SHELF_HOME` changes the application data directory including settings. `import` accepts folders, archives and individual files together. Include a base APK with loose splits and OBBs.
- SDK levels match exactly. Use `unknown` for missing SDK or device information and `--arch none` for releases without native libraries. Use `--type single`, `split` or `expansion`. A blank collection name clears a collection. `--updates available`, `current` or `unknown` requests a fresh Play check outside the interactive shell. Other shelf filters work offline.
- `contents` and `extract` accept either a file or a release ID for the base APK. Omit entry names to extract everything. `export` saves intact files in folders. For multi-file releases choose one of `--apks`, `--apkm`, `--xapk` or `--zip`. Use `default` for the configured destination or specify a folder.

## Play and downloads

```sh
apk-shelf --guest search "Fossify Calculator" --pages 3
apk-shelf search music --page 2 --pages all
apk-shelf details org.fossify.math
apk-shelf details --file packages.txt
apk-shelf purchases --profile Personal --offset 0
apk-shelf history org.fossify.math
apk-shelf download org.example.app --version-code 123
apk-shelf download --file packages.txt --jobs 3 --retries 2 --interactive
apk-shelf updates
apk-shelf update ID1 ID2
```

Search starts at page 1 and loads one page by default. `--pages all` follows available continuations. Package list files contain one package per line and ignore blank lines and lines starting with `#`. `versions` reads local releases. `history` sends the package name to Aptoide and checks each candidate with Play. It returns only confirmed deliveries and reports incomplete checks.

`updates` checks for newer releases and `update` downloads them. Both accept package names or shelf IDs. Without arguments they check the whole shelf. Each recorded device and language combination is checked separately. Filter with `--device px_9a` or `--target-languages en-US,fr-FR` to select an exact target. Even when given an older release ID, the check compares against the newest saved version for that target.

Each `download` or `update` invocation owns a foreground queue. It uses the saved concurrency limit unless you pass `--jobs 1` through `--jobs 8`. `--retries` allows 0–10 additional attempts before import. Use `--interactive` to keep the queue open for manual commands. Enter `status`, `pause 1`, `resume 1`, `cancel 1`, `retry 1` or `clear`. Substitute `all` for a task number. Use `limit 4` to adjust simultaneous downloads in the current queue. `clear` hides finished rows and preserves the final report. `quit` or end of input resumes paused jobs, drains the queue and exits. To stop outstanding work use `cancel all` before `quit`. Once import starts it finishes without interruption. A separate GUI or CLI process has its own queue.

## Controlling a running queue

Start a named queue in one terminal. In a second terminal use the remaining commands.

```sh
apk-shelf download --listen music --profile Personal
apk-shelf queue music add org.example.app 123
apk-shelf queue music status
apk-shelf queue music pause 1
apk-shelf queue music resume 1
apk-shelf queue music limit 3
apk-shelf queue music quit
```

The same `add PACKAGE [CODE]` syntax works inside `--interactive`. New jobs use the queue owner's current Play session. A named CLI queue stays open until `quit`. After `quit` the queue drains. To enable control of a desktop queue, set `APK_SHELF_GUI_QUEUE` to a name before launching the GUI. Use `queue NAME` from the same OS account. The GUI accepts the same controls except `quit`. A GUI limit change lasts for the session. For a persistent change use Settings.

Control is opt-in. Commands and replies use per-user files under `~/.apk-shelf/queues`. No network port is opened. Only enable a listener when you trust processes running as your OS user. They can schedule downloads under the owner's active session. Use distinct queue names for simultaneous instances.

## Accounts and preferences

Use `apk-shelf session --sign-in aas` or `apk-shelf session --sign-in access` in an interactive terminal to enter your email and an existing token with hidden token input. A successful sign-in offers to save a profile. Enter the displayed affirmative answer or `yes` to accept, then choose a name and protection method. Declining keeps the session in this process only. Use `--sign-in` directly with a Play command for a one-off operation. `--json` and `--non-interactive` disable prompts.

```sh
apk-shelf play-devices --query Pixel
apk-shelf play-languages --query French
apk-shelf session --guest --device-profile px_tablet --languages en-US,fr-FR
apk-shelf profile-save Personal --system --startup
apk-shelf profiles
apk-shelf session --profile Personal --languages en-US,fr-FR
apk-shelf startup Personal
apk-shelf startup --off
apk-shelf profile-delete Personal --yes
apk-shelf languages --query Spanish
apk-shelf settings --display-language es --jobs 3
apk-shelf settings --exports default
```

`--guest` ignores credentials and startup. `--profile NAME` explicitly opens a profile. Otherwise Play operations use credentials supplied in the environment, then the configured startup profile, then guest access if neither is configured. An explicit or automatic profile that fails to open returns an error. Changing `--device-profile` or `--languages` on a saved session updates that profile after reconnection. The first language is the primary one.

Opening a password profile from APK Shelf 1.0.0 [upgrades it to Argon2id](desktop.md#sessions-and-profiles) after successful sign-in. The password stays the same. New and upgraded password profiles require APK Shelf 1.0.1 or later.

Supply `APK_SHELF_EMAIL` with exactly one of `APK_SHELF_AAS_TOKEN` or `APK_SHELF_PLAY_ACCESS_TOKEN` via your own secure environment. Avoid putting secrets in command arguments, scripts or shell history. `profile-save NAME` uses those credentials or an explicit `--profile` as its source. It defaults to system storage when available and otherwise requests a password. If a protected save fails because the OS vault is unavailable, the interactive prompt offers password protection without automatic sign-in. Unattended `--system` and `--startup` operations fail if the provider is unavailable. `--password` selects password protection. Only system-protected profiles can use `--startup`. A password prompt uses a terminal with hidden input. For unattended use supply `APK_SHELF_PROFILE_PASSWORD`. When copying from `--profile` to a new password profile, supply the destination password in `APK_SHELF_NEW_PROFILE_PASSWORD`.

If the configured library is unavailable, interactive commands can open the default library for the current invocation or shell. This skips automatic profile selection and leaves the saved path alone. Scripts receive exit code 6 and can specify another location with `--home DIR`.

`settings` reads the desktop preferences. Change `--shelf`, `--exports`, `--adb`, `--jobs` or `--display-language`. Use existing writable directories and the full executable path for ADB. Use `default` to clear a folder, executable or language override. `--reset` restores all defaults. Restart an already running desktop app to pick up external settings changes.

## Android devices and sharing

```sh
apk-shelf devices
apk-shelf install ID1 ID2 SERIAL
apk-shelf open SERIAL https://example.org
apk-shelf screenshot SERIAL screen.png
apk-shelf qr https://example.org link.png
apk-shelf addresses
apk-shelf share ID --bind 192.168.1.10 --seconds 120 --qr share.png
```

Install one release per package on an authorized device. Splits and OBBs use the desktop install workflow. Sharing prints the temporary URL immediately and serves the release until the timeout. The default is loopback for 300 seconds. Pass `--forever` to share until Ctrl+C, or `--seconds N` for a time limit. `--terminal` displays a QR code. Omit the PNG argument to `qr` for a terminal-only code. Choose a local IPv4 address from `addresses` to share over a trusted LAN. Anyone who has the link and can reach the server can download the files over HTTP. Choose a fresh filename for a QR image.

## Sorting, clipboard and artwork

```sh
apk-shelf list --sort bytes --descending
apk-shelf search calculator --pages 2 --sort developer
apk-shelf show ID --copy sha256
apk-shelf contents ID --query assets/ --copy name
apk-shelf icon ID launcher.png --size 512
apk-shelf artwork org.example.app ./images
apk-shelf qr https://example.org
apk-shelf share ID --bind 192.168.1.10 --forever --terminal --copy url
```

Use `--sort FIELD` on `list`, `versions`, `contents`, `search`, `details`, `purchases` and `updates`. Common fields include `title`, `package`, `developer`, `version` and `code`. The shelf also supports `added`, `collection`, `device`, `bytes`, `minSdk`, `targetSdk` and `id`. Contents use `name` or `bytes`. By default, Play retains its own result order. `--copy FIELD` explicitly copies one result column, with multiple values on separate lines. Use `--json` to inspect the field names. Clipboard support uses Windows desktop clipboard, macOS pbcopy or a Linux clipboard helper (wl-copy, xclip or xsel) available to the running app.

`icon` uses the desktop launcher icon renderer, including split resources. It needs a graphical environment. `artwork` saves Play images as PNG files. Choose `--icon` or `--screenshots` to limit the selection. Use a fresh output directory to avoid filename collisions.

## Scripts and shell completion

`--json` produces one UTF-8 JSON object with `ok`, `code`, `command`, `data` and `errors`. Data and errors are arrays. The JSON keys, status codes, commands and switches stay stable across display languages. Rows are command-specific Kotlin serialization models. Optional fields vary by command. Human-readable messages use the selected language. The `session` response includes the account email, so treat its output as personal information. For instance `apk-shelf list --json` on an empty shelf returns `{"ok":true,"code":0,"command":"list","data":[],"errors":[]}`. Progress and diagnostics in text mode go to stderr. `--lang TAG` overrides the saved display language for one invocation.

`--json` implies `--non-interactive`, which suppresses CLI prompts. Both modes reject `--interactive`. Deletion requires an interactive confirmation or `--yes`. The operating system may separately require keychain access.

| Exit | Meaning |
| --- | --- |
| 0 | Success |
| 1 | Operation failed or data rejected |
| 2 | Invalid arguments or missing confirmation |
| 3 | Missing item |
| 4 | Account, profile or secure storage failure |
| 5 | Play, history or transfer failure |
| 6 | Filesystem, database or download import failure |
| 7 | ADB failure |
| 8 | Partial results or mixed batch failures |
| 130 | Cancelled |

Generate a completion script with `apk-shelf completion SHELL`. Load the appropriate script in the current shell.

| Shell | Command |
| --- | --- |
| PowerShell | `apk-shelf completion powershell \| Out-String \| Invoke-Expression` |
| Bash | `source <(apk-shelf completion bash)` |
| Zsh | `autoload -Uz compinit && compinit && source <(apk-shelf completion zsh)` |
| Fish | `apk-shelf completion fish \| source` |
