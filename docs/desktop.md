# Desktop guide

[APK Shelf](../README.md) / Desktop guide

[Install](#installation) · [Library](#library) · [Google Play](#google-play) · [Updates](#versions-and-updates) · [Export](#export-and-sharing) · [Devices](#android-devices) · [Profiles](#sessions-and-profiles) · [Storage](#settings-and-storage)

## Installation

Choose the package matching your operating system and processor. Every application image includes its own Java and JavaFX runtime. Keep the extracted directory intact.

| Target | Packages | Launch |
| --- | --- | --- |
| Windows x64 | ZIP, per-user MSI | Open **APK Shelf.exe** or use the Start menu |
| macOS Apple Silicon | App ZIP, DMG, PKG | Open **APK Shelf.app** |
| macOS Intel | App ZIP, DMG, PKG | Open **APK Shelf.app** |
| Linux x64 | tar.gz, DEB, RPM, AppImage, Flatpak | Run `apk-shelf/bin/apk-shelf` from the extracted tarball or use the installed launcher |
| Linux ARM64 | tar.gz, DEB, RPM, AppImage, Flatpak | Same as Linux x64 |

On Linux use a desktop with GTK 3 and X11 or XWayland. Install fonts for your display language. Use the DEB or RPM with the system package manager. Make an AppImage executable with `chmod +x` before launching it. If FUSE is unavailable, run the AppImage with `--appimage-extract-and-run`. Native packages use the host's compatible system libraries.

**Portable TAR.GZ** runs directly after extraction. To add it to your applications menu, keep the folder where you want it and run `./apk-shelf/install-desktop.sh` as your normal user. Run the script again after moving the folder. Use `./apk-shelf/install-desktop.sh --remove` before deleting the folder to remove only the portable shortcut and icons. This uses `$XDG_DATA_HOME` or `~/.local/share` and leaves system packages and your shelf untouched.

Install a local Flatpak with `flatpak install --user --bundle <file.flatpak>` and launch it with `flatpak run com.smushytaco.apkshelf`. It uses the Freedesktop 25.08 runtime. The [sandbox](https://docs.flatpak.org/en/latest/sandbox-permissions.html) allows network access, Downloads and read-only access to `~/Android/Sdk/platform-tools`. For other folders, grant the specific directory in your desktop's Flatpak permissions. Direct USB access and access to the host keyring are off by default. Use a password profile inside the sandbox. For USB on Flatpak versions supporting it, `flatpak override --user --device=usb com.smushytaco.apkshelf` grants access to USB devices. A native package works without that override.

Use Command on macOS and Ctrl elsewhere. Hold that key and press 1–5 to navigate, F to focus the current search box, or comma to open Settings.

See [CLI setup](cli.md#cli-installation-and-removal) to use `apk-shelf` from a terminal. See [Languages](languages.md) for installer language overrides.

## Uninstall on macOS

Quit APK Shelf and stop any running CLI commands. Download the `.uninstall.sh` file alongside the PKG, DMG or ZIP. Open Terminal in the download folder and substitute the filename you downloaded. The script works on both Intel and Apple Silicon.

```sh
helper=./APK-Shelf-1.0.1-macos-arm64.uninstall.sh
bash "$helper" --dry-run
bash "$helper"
```

Run it as your usual macOS user. The script asks for administrator authorization when needed for the system installation. It checks the bundle identifier before removing `/Applications/APK Shelf.app`, removes the optional `/usr/local/bin/apk-shelf` link only when it targets that app, and forgets APK Shelf’s app and CLI package receipts. It also checks the current user’s CLI ownership marker and the exact Bash, Zsh and Fish startup blocks installed by APK Shelf.

**Normal removal keeps your settings, saved profiles, Keychain entries, downloaded files and library index.** Use `--app "$HOME/Applications/APK Shelf.app"` for a copy installed there. A custom app path leaves the system link and PKG receipts alone. Add `--bin "$HOME/bin"` if you used that directory with `install-cli`.

### Optional data removal

Back up your library first. Run the preview **before removing the app**. The app is needed to verify and delete each Keychain-backed profile. If a key is inaccessible, resolve the problem and retry while the app is still installed.

```sh
bash "$helper" --dry-run --purge
bash "$helper" --purge
```

- `--purge` removes the settings saved in `~/Library/Application Support/APK Shelf`, recognized profiles in the selected library, the startup selection and the Keychain items belonging to those profiles. Copies of a profile that share its key will also lose access.
- By default, the script checks the library in that same folder. For a custom library, pass its absolute path explicitly, for example `--purge --library "$HOME/My shelf"`. The script does not follow a saved folder preference or `APK_SHELF_HOME` to discover other data. Settings in a custom home stay there.
- To delete the selected library, type **DELETE** at the separate prompt. Press Return to keep it. This deletes the database and indexed APK and OBB files. It leaves exports, unrelated files and other libraries alone.
- `--yes` skips the prompts and always keeps the library, even with `--purge`. System removal in this mode requires existing administrator authorization. Run `sudo -v` first if necessary, then run the script as your usual user.

Use `--help` for the options and [`--lang`](languages.md#macos-installer-language) to change the language.

## Library

- **Import** one or more APKs, or drop a directory onto My shelf. Select the base APK, splits and optional expansion files together. Imported OBB extensions are stored as lowercase `.obb`, including those inside archives. You can also import ZIP-based APKM, XAPK and SAI-style APKS files containing one device variant each. Select plain ZIP files individually to import them. Directory scans skip generic ZIPs. For a Google bundletool APK set, extract the desired variant first. Encrypted archives are unsupported. The library identifies releases from their manifests, deduplicates identical file sets and keeps the originals in place.
- **Details** shows release information and requested devices and languages. **Files & storage** lists component sizes and lets you copy the storage path and base APK checksum. Search permissions or browse **Base APK contents** to extract individual files or unpack the archive with binary Android XML decoded. Use **Export** to keep the APKs intact.
  - If the destination treats two names as identical, extraction adds a number before the extension, such as `res/-x8 (2).xml`. The output folder includes `apk-shelf-renames.json` mapping each renamed APK path to its extracted path. The report is numbered too if the APK already contains a file with that name.
- Use Ctrl (Command on macOS) or Shift to select several releases for export, installation, categorization or removal. **Collection** assigns a name for filtering. **Remove** deletes the archived copy.

- **My shelf → All devices** filters releases by the Play device used to download them. Each row shows the requested languages. Identical APK and OBB sets share storage, even across devices. Hover over the Device cell or open **Details** to see every recorded combination. Imports and older releases appear as **Unknown** until an identical Play download identifies a target.
- **My shelf** reads launcher icons locally from APK resources and uses an initial when an icon cannot be rendered.
- **My shelf → Filters** combines developer, native architecture, exact minimum and target SDK levels, installation type and update status with the existing search, device and collection controls. The first use indexes older APKs locally. Architectures are detected from native libraries in the base and splits. **Check updates** refreshes developer information and checks Play offers for this session. Update filters compare each saved release with those offers. Unchecked or unavailable offers appear as **Not verified**.

## Google Play

- **Google Play** searches the public Play catalog for both guests and signed-in users. **Load more** appends new packages from the same search. Public results can include apps unavailable to your account or device. Package lookup, app details and downloads still use your active Play session and device.
- APK Shelf requests full releases, including any OBB files and install-time asset splits supplied by Play. Fast-follow and on-demand asset packs are managed separately by Play and may be unavailable after sideloading.
- **Google Play → Device** selects the device used to check compatibility and request downloads. The default is Google Pixel 9a (`px_9a`). Guest changes last for this session. Downloads already queued keep their original device.
- Search by device name or ID in **Google Play**, **Session** and the **My shelf** device filter. Use the arrow keys and Enter to choose a result, or Escape to dismiss. My shelf lists only devices associated with saved releases.
- Switching devices while signed in establishes a new Play session for the same account and language. APK Shelf updates the active saved profile after validation. Password-protected profiles ask for the local profile password. If the switch fails, the previous session stays active. An expired Play access token may require signing in again under **Session**.
- **Open list** accepts a text file with one package name per line. Select the apps you want and use **Download to shelf**. For a specific build, select one app and choose **Versions**.
- **Google Play → Languages** lets you search by name, region or language tag. Select a primary language for store text and add other languages for downloads. Click a tag to remove it. The same controls appear under **Session**. Google Play decides which language splits to deliver. APK Shelf records the requested languages. Saved profiles remember both the primary and additional languages.

### Downloads

- **Downloads** shows bytes received and transfer speed, with a percentage and estimated time left when the total is known. Pause frees a download slot. Resume keeps completed parts and requests the remaining bytes of the current file. If the server ignores the range request, that file starts over. Pauses last for the current session. Cancel, retry failed downloads, or clear finished entries from this page.

## Versions and updates

- **My shelf → Check updates** compares the highest archived version of each package for each recorded device and language combination across all collections. Unknown releases use the current device and languages. Checks use your current account or guest access and keep your profile unchanged. Choose **Download to shelf** to save selected updates alongside the originals using the settings shown for each row.
- **Versions** is available for a single selection on **My shelf** and **Google Play**. Choose a saved release and **Show on shelf** to select it for export or installation. Selecting an older copy does not downgrade an installed app.
- Under **Google Play download**, choose **Latest available**, **Enter a version code**, or click **Load history**. This optional lookup sends the package name to Aptoide for up to 50 candidate codes. No Play credentials are sent to Aptoide. APK Shelf checks those codes and the current release one at a time against Google Play using your active session and device profile. Only exact matches with usable delivery links appear as numbered releases. **On shelf** marks codes saved for the selected device and languages. **Refresh** checks again.
- Availability checks skip acquisition and purchase requests and do not download APKs. Some releases may require acquisition or may lack version metadata, so the list can be incomplete. Play can also change availability. APK Shelf verifies the version again during download. Your saved releases remain accessible regardless of Play availability.

## Export and sharing

- **Export → Folder** copies each complete release to a new directory. All four archive formats appear when every selected release has splits or OBB expansion files. Each archive contains one release, including all its original APKs and OBBs. A selection that includes a standalone APK offers Folder only.
  - Export names include the package, version code, Play device IDs, requested language tags and a short release ID, for example `org.fossify.math-10-px_tablet-en-US+fr-FR-68397423.xapk`. Imports without recorded devices use `unknown`.
  - Devices with the same language list share a group, such as `px_9a+px_tablet-en-US`. Different lists stay paired with their devices, separated by `__`. Long names are shortened to fit the destination. Existing files and folders are never replaced.
  - **XAPK** uses a v2 manifest with installation paths under `Android/obb/<package>/`.
  - **APKS** uses SAI metadata for the APKs and stores OBBs at the archive root. Choose an installer that supports expansion files. Some installers only install the APKs.
  - **APKM** uses the unencrypted v5 layout with `base.apk`, any `split_*.apk` files and root-level OBBs listed in `info.json`. The outer archive is unsigned, so installers requiring an APKMirror signature may reject it.
  - **ZIP** stores the same files as the folder export at the archive root without installer metadata.
  - All formats preserve APK signatures. Device-specific splits retain their original compatibility.
- **Share** serves the selected release on a local interface while the dialog is open. A phone on the same network can scan the QR code. A single APK downloads directly. A split release downloads as a ZIP containing its components.

Share only on a trusted network. Anyone who can reach the temporary HTTP link can download the release while it is available.

## Android devices

- **Devices** uses Android SDK Platform-Tools. Connect a device with USB debugging enabled, approve the computer on the device, and choose **Find devices**. Install a base APK or a split set, push expansion files, capture a screenshot, or send a link. Choose a native executable for the host CPU. APK Shelf checks your explicit setting first, then `ANDROID_HOME`, `ANDROID_SDK_ROOT`, standard SDK and tool locations, and finally PATH. Linux users may need device-specific udev rules. For macOS it checks both Homebrew prefixes.

## Sessions and profiles

- **Google Play → Session** accepts your email and either an **AAS token** or a **Google Play OAuth token**. Choose the latter only for an access token already issued for Google Play. APK Shelf validates it directly. Browser sign-in codes, cookies and general Google sign-in tokens are unsupported. APK Shelf does not exchange an access token for an AAS token.
- After signing in, choose **Save profile** or **Not now**. Skipping the prompt keeps the session in memory only. You can still save it later under **Profiles**. Guest sessions, opening a saved profile and automatic sign-in skip the prompt. An access-token-only profile works until the token expires. Only AAS-backed sessions can renew automatically.
- **Automatic sign-in** uses Windows DPAPI, Apple Keychain or Linux Secret Service. Choose the system option, give the profile a name, check **Sign in automatically on startup** and save. Anyone with access to your unlocked desktop session may be able to open that profile. Use a separate password on shared logins.
- Windows keeps the existing DPAPI format. On macOS and Linux, the vault holds a random key per profile and the local file contains an AES-256-GCM encrypted session. Keep the original account and vault available. Copying the file alone does not transfer the key. Linux needs libsecret and a running, unlocked Secret Service provider, such as GNOME Keyring. APK Shelf checks the default Linux keyring without prompting for an unlock. If it is locked, missing or unresponsive, the save dialog selects password protection and hides automatic sign-in. If access fails while saving, the dialog reopens with your chosen profile name and asks for a password. You can cancel and keep using the current session. Unlock the keyring and reopen Profiles to retry system protection. A password cannot unlock an existing keyring-protected profile.
- Linux keyring checks wait up to two seconds. Individual reads, writes and removals wait up to six seconds each. A save can involve several calls, including verification and cleanup. APK Shelf requests cancellation on timeout and limits how many native operations may remain blocked.
- **Profile password** keeps a portable, manually unlocked copy encrypted with AES-256-GCM. Starting with APK Shelf 1.0.1, [ArgonLane](https://github.com/SmushyTaco/ArgonLane) derives the key using Argon2id v1.3 with 64 MiB of memory, three passes, four lanes and a fresh 16-byte salt per save. To enable automatic sign-in, unlock the profile and save the session under a new name with system protection.
- **Upgrading from 1.0.0** — The first successful sign-in with a PBKDF2-protected profile automatically re-encrypts it using Argon2id with the same password. APK Shelf 1.0.0 cannot open new or upgraded password profiles. Update other installations before sharing a profile file. System-protected profiles are unchanged.
- In **Profiles**, select a system-protected profile and **Use at startup** to change the default, or choose **Turn off automatic sign-in**. Deleting the startup profile also turns off automatic sign-in. **Use guest** changes only the current session.
- The desktop app opens My shelf while validating the selected Play session. It uses the saved device profile and locale, and renews expired sessions when possible. If a profile is missing, locked to another account or computer, or Play cannot validate it, the app stays in guest mode. Reopen the profile to retry. Revoked credentials may require a new sign-in.

### How to get an AAS token

APK Shelf does not exchange browser cookies or login codes for an AAS token. You can generate one once using a desktop browser and [apkeep](https://github.com/EFForg/apkeep):

1. Open a private or incognito window in your browser and go to `https://accounts.google.com/embedded/setup/v2/android`.
2. Open Developer Tools (`F12`, or `Ctrl+Shift+I` on Windows/Linux and `Cmd+Option+I` on macOS).
3. Sign in with your Google account and accept the Terms of Service prompt.
4. Open the **Storage** tab (Firefox) or **Application** tab (Chrome/Edge), expand **Cookies**, and select `https://accounts.google.com`.
5. Locate the `oauth_token` cookie and copy its value (it starts with `oauth2_4/`).
6. Download a release binary from [EFForg/apkeep](https://github.com/EFForg/apkeep/releases/latest) (or install it with `cargo install apkeep`).
7. Exchange the single-use `oauth_token` for a reusable AAS token in a terminal:

   ```sh
   apkeep -e someone@gmail.com --oauth-token oauth2_4/YOUR_COPIED_TOKEN
   ```

   On Windows, use `.\apkeep.exe` and leave the token unquoted.
8. Copy the `aas_et/...` string printed in the output and paste it with your email address under **Google Play → Session**.


## Settings and storage

- **Settings** lets you choose the library folder, default export and extraction folder, simultaneous download limit (1–8, default 2) and path to `adb.exe` on Windows or `adb` on macOS and Linux. Save changes to apply them. A library change takes effect after restarting. It opens the chosen library and its profiles, leaving the original files in place. Choose the previous folder again to switch back. Reset a field and save to restore its default.

The default data directory follows your desktop account. Export and extraction start in the configured Downloads directory when available, then `~/Downloads` or your home folder.

| Desktop | Default data directory |
| --- | --- |
| Windows | `%LOCALAPPDATA%\APK Shelf` |
| macOS | `~/Library/Application Support/APK Shelf` |
| Linux | `$XDG_DATA_HOME/apk-shelf` or `~/.local/share/apk-shelf` |
| Flatpak | `~/.var/app/com.smushytaco.apkshelf/data/apk-shelf` |

Each archived release is stored under `packages/<release-ID>`. Select **Details** on My shelf to see its exact folder. The catalog is in `shelf.sqlite`. Set `APK_SHELF_HOME` to change the default data folder for both launchers. Settings are saved in `settings.properties` there. A configured library folder takes precedence over the default. Back up the whole folder with both launchers closed.
