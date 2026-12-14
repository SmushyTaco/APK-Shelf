# Build and packaging

[APK Shelf](../README.md) / Build and packaging

## Build from source

Install a native **JDK 25** matching the target architecture and set `JAVA_HOME`. The first build downloads Gradle and the Maven dependencies. Run [jpackage](https://docs.oracle.com/en/java/javase/25/docs/specs/man/jpackage.html) on the target OS through the following Gradle tasks. Linux packaging needs a graphical session or Xvfb to render the launcher icon.

The Gradle configuration cache is enabled by default in `gradle.properties`. Plugin, dependency and JDK versions live in `gradle/libs.versions.toml`. The `java` entry selects the application toolchain. When changing `gradleJava`, run `./gradlew updateDaemonJvm` (or `.\gradlew.bat updateDaemonJvm` in PowerShell) and keep the generated `gradle/gradle-daemon-jvm.properties` with the catalog. Gradle uses that file to select a locally installed JDK before reading the build.

| Goal | Windows PowerShell | macOS and Linux |
| --- | --- | --- |
| Run tests | `.\gradlew.bat test` | `bash gradlew test` |
| Start the GUI | `.\gradlew.bat run` | `bash gradlew run` |
| Build the app directory | `.\gradlew.bat packageDesktop` | `bash gradlew packageDesktop` |
| Build a portable archive | `.\gradlew.bat packagePortable` | `bash gradlew packagePortable` |
| Generate every format for this host | `.\gradlew.bat packageAll` | `bash gradlew packageAll` |

`packageWindows`, `packageMacOS` and `packageLinux` select the matching native image under `build/windows`, `build/macos` or `build/linux`. Distributable files are under `build/distributions/APK-Shelf-<version>-<os>-<cpu>.*`. Use `packageInstaller` for native installers only.

- **Windows** requires the .NET SDK, WiX and a 64-bit MinGW-w64 GCC toolchain for `packageMsi`. Put `gcc.exe` on PATH or set `APK_SHELF_MINGW_CC` to its absolute path. The small Windows language action runs before the JVM is installed and links only to Kernel32 and Windows Installer. Install with `dotnet tool install --global wix --version 5.0.2`, put the .NET tools directory on PATH and run `wix extension add -g WixToolset.Util.wixext/5.0.2` and `wix extension add -g WixToolset.UI.wixext/5.0.2`. The portable ZIP needs neither WiX nor GCC.
- **macOS** uses `ditto` for ZIP with `packageDmg` for a disk image and `packagePkg` for an installer with optional CLI integration. The default builds lack a Developer ID signature and Gatekeeper may block them. For release builds, set `APK_SHELF_MAC_IDENTITY` to your signing identity's team or user name, optionally set `APK_SHELF_MAC_KEYCHAIN`, and run `packageAll`. With an existing notarytool Keychain profile named in `APK_SHELF_NOTARY_PROFILE`, the separate `notarizeDmg` task submits the signed DMG to Apple, then staples and validates the accepted ticket. Set `APK_SHELF_INSTALLER_IDENTITY` to a Developer ID Installer certificate name alongside the app signing identity to sign the PKG. Use `notarizePkg` to submit and staple the signed PKG. The ZIP is separate. Normal builds never submit anything.
- **Linux** builds all five formats from the same jpackage image. `packageDeb` uses `dpkg-deb` with `--root-owner-group` and `packageRpm` uses `rpmbuild`. Install `desktop-file-utils` to validate the launcher during packaging. The CI checks also use `rpm2cpio` and `cpio` to inspect the RPM. `packageAppImage` needs bash, curl, coreutils, desktop-file-utils and zsync. It verifies the architecture-specific appimagetool 1.9.1 SHA-256 before execution. For offline packaging, set `APPIMAGETOOL` to the same downloaded file. For `packageFlatpak`, install Flatpak, `appstream` and `appstream-compose` (providing `appstreamcli compose`) and enable Flathub, then run `flatpak install --user flathub org.freedesktop.Platform//25.08 org.freedesktop.Sdk//25.08`.

The desktop workflow in `.github/workflows/desktop.yml` builds on five native runners, runs tests, and attaches packages to the workflow run. It does not publish releases. For local UI smoke tests set `APK_SHELF_UI_TESTS=true` and run `test` on a desktop. On macOS and Linux, `APK_SHELF_NATIVE_TESTS=true` also writes, reads and deletes a temporary test key using the current account's vault. The ordinary tests use an in-memory vault on those systems.

## Linux icons

All five Linux packages include the scalable SVG and seven square PNGs rendered directly from it at 32, 48, 64, 128, 256, 512 and 1024 pixels. The 1024 px image uses the `hicolor/512x512@2/apps` slot for a 512 px icon at double density. Desktops choose the artwork by name, size and scale. The launcher and AppImage thumbnail retain a standard 512 px PNG. DEB and RPM own all installed icon files.

[Flatpak's published icon guidance](https://docs.flatpak.org/en/latest/conventions.html#application-icons) lists 512×512 as the maximum. The local bundle also supplies the optional double-density asset. CI checks both its packaged and exported files. A desktop or distribution service may ignore the extra size.

## Implementation

All application and test sources use Kotlin under `com.smushytaco.apkshelf`. The Kotlin DSL build uses Kotlin 2.5.0, Gradle 9.9.4 and JVM target 25.

| Component | Version | Role |
| --- | --- | --- |
| JavaFX Controls | 27.0.1.1 | Desktop interface |
| ICU4J | 79.1 | Localized messages, number formatting, plural rules and text direction |
| SQLite JDBC | 3.55.0.0 | Catalog |
| Java Foreign Function & Memory API | JDK 25 | DPAPI, Keychain, Secret Service and native Downloads folder lookup |
| Okapi Barcode | 0.6.0 | QR codes |
| ARSCLib | 1.4.0 | Binary manifests and Android resources |
| kotlinx.serialization JSON | 1.13.0 | CLI responses, queue messages, archive metadata, version history and profile data |
| picocli | 4.7.7 | Command-line interface |
| Aurora gplayapi | 4.0.0 | Search, sessions, Play metadata and delivery |
| kotlinx.coroutines | 1.11.0 | Asynchronous work and JavaFX dispatch |
| JUnit Jupiter / Platform launcher | 6.1.3 | Tests |

The sidebar logo and empty library illustration use SVG paths from `src/main/resources/com/smushytaco/apkshelf`. The `renderIcon` task creates a nine-size Windows ICO, seven-size macOS ICNS or seven Linux PNGs from `mark.svg` during packaging. Run `renderLinuxIcons` on any supported desktop to generate the PNGs under `build/generated/branding/linux`.

A Gradle artifact transform exposes the JVM classes and device profiles from Aurora’s published AAR. The build retains Aurora’s published transitive dependencies, including protobuf-javalite and its OkHttp transport. APK downloads use the JDK HTTP client, local sharing uses JDK HttpServer, and desktop packaging uses jpackage. [Aurora gplayapi 4.0.0](https://gitlab.com/AuroraOSS/gplayapi/-/tree/4.0.0)
