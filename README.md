# APK Shelf

**A desktop library for Android apps, with a graphical interface and a command line.** Keep several versions of an app, see which files belong to each device, and install the release you choose. Both interfaces use the same local library on Windows, macOS and Linux.

[Install](#install) · [Desktop tour](#desktop-tour) · [Command line](#command-line) · [Build from source](#build-from-source) · [Guides](#guides)

![My shelf showing two Calculator 1.4.0 releases, one for a Pixel Tablet and one shared by two phones](docs/screenshots/shelf.png)

*One app, one version, two sets of files.* The tablet received different APKs from the phones. Both phones received identical files, so APK Shelf stores their copy once and remembers both requests.

## Install

On GitHub, open **Actions → Desktop packages**, select a successful run, and scroll to **Artifacts**. Download the ZIP for your operating system and processor, then unpack it to find the installers and portable builds. Each build includes Java, JavaFX and the CLI.

| Platform | Packages | Getting started |
| --- | --- | --- |
| Windows x64 | MSI, ZIP | Run the MSI or unpack the portable ZIP and open **APK Shelf.exe**. |
| macOS Apple Silicon or Intel | PKG, DMG, ZIP | Choose `macos-arm64` for Apple Silicon or `macos-x64` for Intel. Open **APK Shelf.app** from Applications. |
| Linux x64 or ARM64 | DEB, RPM, AppImage, Flatpak, tar.gz | Install the package for your distribution or extract the tarball and run `./apk-shelf/bin/apk-shelf`. |

For terminal access, select **Add apk-shelf to PATH** in the Windows MSI or the command-line component under **Customize** in the macOS PKG. DEB and RPM install the command automatically. See [CLI setup for every package](docs/cli.md#cli-installation-and-removal) and [Linux installation notes](docs/desktop.md#installation).

On macOS, download the [uninstall script](docs/desktop.md#uninstall-on-macos) alongside the PKG, DMG or ZIP. Use `--dry-run` to preview removal. Your library and profiles are kept by default.

## Desktop tour

### Start with an APK you already have

1. Open **My shelf → Import APKs** or drop a folder onto the shelf. For a split app, include the base APK, its splits and any OBB expansion files together.
2. Double-click a release to inspect its files, permissions and Android SDK requirements. **Files & storage** shows the saved location and the base APK’s SHA-256 checksum.
3. Use **Collection** to group releases. Filter the table by device, architecture or Android SDK level.

These steps work offline. APK Shelf copies imported files into its library and leaves the originals in place.

| Inspect a release | Choose a version |
| --- | --- |
| [![Details showing the SDK levels and both phone profiles for Calculator](docs/screenshots/details.png)](docs/screenshots/details.png) | [![Versions dialog with a saved tablet release and Google Play download options](docs/screenshots/versions.png)](docs/screenshots/versions.png) |
| **Details** shows which devices and languages share this copy. Open **Base APK contents** to extract individual files. | **Versions** opens a saved release or requests another build from Google Play. **Load history** checks candidate versions from Aptoide against Play. |

### Find an app on Google Play

Set **Device** and **Languages** to tell Google Play which build and language files to send. Search by name, look up an exact package ID, or use **Open list** to load a text file with one package ID per line.

| Google Play | Downloads |
| --- | --- |
| [![Google Play results for Spotify with developer names and package IDs](docs/screenshots/google-play.png)](docs/screenshots/google-play.png) | [![Calculator download showing the current APK, progress and transfer speed](docs/screenshots/downloads.png)](docs/screenshots/downloads.png) |
| Search as a guest or use a [saved profile](docs/desktop.md#sessions-and-profiles). Select one or more apps and click **Download to shelf**. | Pause, resume, retry or cancel transfers. Completed releases appear in **My shelf**. |

**Check updates** on **My shelf** compares the newest saved release for each device and language combination with Google Play. Choose which updates to download. Older releases stay available.

Google Play controls availability. A search result may be unavailable for your account or device. Apps that fetch assets after installation may need Google Play to finish setup. [Read about version checks and delivery](docs/desktop.md#versions-and-updates).

### Export, share or install

- **Export** copies the complete release to a folder. If every selected release has splits or expansion files, you can also choose XAPK, APKS, APKM or ZIP. [Compare archive formats](docs/desktop.md#export-and-sharing).
- **Share** displays a QR code for a temporary download link. Use a trusted network and close the dialog when you’re finished.
- **Install** sends the selected APKs and any OBB files to an authorized Android device using Android Debug Bridge (ADB).

<details>
<summary><strong>Devices and Settings</strong> · Connect a phone, change folders or switch languages</summary>

### Connect a phone

Install Android SDK Platform-Tools, enable USB debugging on the phone and approve the computer. Choose **Devices → Find devices**, choose the phone and select a saved release. Choose your connected phone here even if you used a different profile to download the app from Google Play.

![Devices page with controls to find a phone, install a release, capture a screenshot and send a link](docs/screenshots/devices.png)

### Customize your workspace

In **Settings**, choose from [68 display languages and varieties](docs/languages.md), set the number of simultaneous downloads, or select an ADB executable. Changing the display language leaves your Google Play languages intact.

Changing the library folder opens a different library after restart. Your existing files stay in their original folder. See [storage locations and backups](docs/desktop.md#settings-and-storage).

![Settings showing separate library and export folders, display language, download limit and ADB path](docs/screenshots/settings.png)

</details>

**Keyboard shortcuts** · Hold Ctrl on Windows or Linux, or Command on macOS. Press **1–5** to switch pages, **F** to focus search or **,** to open Settings.

## Command line

Use `apk-shelf` to work with the same releases you see on the desktop. Start with `apk-shelf --help` or ask for help with a command such as `apk-shelf help export`.

### Find and export a release

To try this on your own files, replace `app.apk` with a path to an APK or a folder containing a split release.

```sh
apk-shelf import app.apk
apk-shelf stats
apk-shelf list
```

A **package ID** identifies the app. A **release ID** identifies one saved set of files. In the [shelf screenshot](docs/screenshots/shelf.png), both rows have the package ID `org.fossify.math`. Filter by device to find the tablet copy.

```sh
apk-shelf versions org.fossify.math
apk-shelf list --device px_tablet --type split
```

Replace `RELEASE_ID` with the first field from the matching row. Use `default` to export to your configured destination, or give a directory path.

```sh
apk-shelf show RELEASE_ID
apk-shelf export RELEASE_ID default
apk-shelf export RELEASE_ID ./exports --xapk
```

The XAPK command needs a release with splits or OBB files. To install a saved copy, run `apk-shelf devices`, then `apk-shelf install RELEASE_ID SERIAL` with the device serial from that list.

### Work interactively

Run `apk-shelf shell` to keep a session open. Inside the shell, omit the executable name. This example selects a guest session for a tablet, requests English and French, and checks the shelf for updates.

```text
session --guest --device-profile px_tablet --languages en-US,fr-FR
search "Fossify Calculator"
updates
list --updates available
exit
```

Use `updates` to check availability. Use `update` to download newer releases.

### Automate a task

Add `--json` for structured output without prompts. For example, this PowerShell command lists split releases from largest to smallest.

```powershell
$result = apk-shelf list --type split --sort bytes --descending --json | ConvertFrom-Json
if ($result.ok) {
    $result.data | Select-Object title, version, bytes, id
}
```

JSON field names stay the same across display languages. The [CLI reference](docs/cli.md) covers batch downloads, queue controls, profiles, shell completion and exit codes.

## Build from source

Install **JDK 25** for your platform and set `JAVA_HOME`. Run the Gradle wrapper from the project root.

| Task | Windows PowerShell | macOS and Linux |
| --- | --- | --- |
| Launch the desktop app | `.\gradlew.bat run` | `bash gradlew run` |
| Run tests | `.\gradlew.bat test` | `bash gradlew test` |
| Build packages for this host | `.\gradlew.bat packageAll` | `bash gradlew packageAll` |

Native installers require [additional platform tools](docs/building.md). Gradle writes the packages to `build/distributions/`. The `desktop.yml` workflow runs the build on all five targets and uploads the files to the workflow run.

## Guides

| Guide | What you’ll find |
| --- | --- |
| [Desktop guide](docs/desktop.md) | Imports, compatible archives, profiles, device setup and backups |
| [Command-line reference](docs/cli.md) | Installation, examples, interactive sessions and scripting |
| [Languages and localization](docs/languages.md) | Locale codes, right-to-left layouts, installer languages and contributing a translation |
| [Build and packaging](docs/building.md) | Toolchains, signing, native packages and project dependencies |

