# Languages and localization

[APK Shelf](../README.md) / Languages and localization

[Display language](#display-language) · [Windows](#windows-installer-language) · [macOS](#macos-installer-language) · [Linux](#linux-installer-language) · [Translate APK Shelf](#adding-a-translation)

## Display language

Open **Settings → Display language** and search by native name, English name or tag. Choose a language or **System default** and click **Save settings**. The interface changes immediately. The Google Play store language and the languages requested for downloads remain independent. App listings, file names and messages supplied by external tools or the operating system keep their original text.

![My shelf with Arabic controls and right-to-left navigation](screenshots/arabic.png)

APK Shelf offers 68 display languages and varieties, including nine Arabic varieties. Hebrew uses niqqud. Urdu, Dakhini and the Persian translations include vowel marks. Tajik uses Cyrillic. You can search the language picker without vowel marks or accents.

| Display language | Saved tag | Formatting |
| --- | --- | --- |
| English | `en` | `en` |
| Spanish | `es` | `es` |
| Modern Hebrew | `he` | `he` |
| Urdu | `ur` | `ur` |
| Dakhini Urdu | `dcc` | `ur-IN` |
| Iranian Persian (Farsi) | `fa-IR` | `fa-IR` |
| Afghan Persian (Dari) | `fa-AF` | `fa-AF` |
| Colloquial Tehrani Persian | `fa-IR-x-tehrani` | `fa-IR` |
| Tajik (Tajiki) | `tg` | `tg` |
| Northern Kurdish (Kurmanji) | `kmr` | `ku-Latn` |
| Central Kurdish (Sorani) | `ckb` | `ckb` |
| Pashto | `ps` | `ps` |
| Vietnamese | `vi` | `vi` |
| Bulgarian | `bg` | `bg` |
| Serbian (Cyrillic) | `sr-Cyrl` | `sr-Cyrl` |
| Croatian | `hr` | `hr` |
| Slovak | `sk` | `sk` |
| Catalan | `ca` | `ca` |
| Albanian | `sq` | `sq` |
| Thai | `th` | `th` |
| Bengali | `bn` | `bn` |
| Czech | `cs` | `cs` |
| Romanian | `ro` | `ro` |
| Hungarian | `hu` | `hu` |
| Greek | `el` | `el` |
| Swedish | `sv` | `sv` |
| Danish | `da` | `da` |
| Norwegian Bokmål | `nb` | `nb` |
| Finnish | `fi` | `fi` |
| Malay | `ms` | `ms` |
| Filipino | `fil` | `fil` |
| Serbian (Latin) | `sr-Latn` | `sr-Latn` |
| Romansh (Rumantsch Grischun) | `rm` | `rm` |
| German | `de` | `de` |
| French | `fr` | `fr` |
| Italian | `it` | `it` |
| Portuguese (Brazil) | `pt-BR` | `pt-BR` |
| Portuguese (Portugal) | `pt-PT` | `pt-PT` |
| Russian | `ru` | `ru` |
| Chinese (Simplified) | `zh-Hans` | `zh-Hans` |
| Chinese (Traditional) | `zh-Hant` | `zh-Hant` |
| Japanese | `ja` | `ja` |
| Korean | `ko` | `ko` |
| Hindi | `hi` | `hi` |
| Turkish | `tr` | `tr` |
| Indonesian | `id` | `id` |
| Polish | `pl` | `pl` |
| Dutch | `nl` | `nl` |
| Ukrainian | `uk` | `uk` |
| Lithuanian | `lt` | `lt` |
| Georgian | `ka` | `ka` |
| Macedonian | `mk` | `mk` |
| Eastern Armenian | `hy` | `hy` |
| Western Armenian | `hyw` | `hy` |
| Amharic | `am` | `am` |
| Tigrinya (Eritrea) | `ti` | `ti` |
| Malayalam | `ml` | `ml` |
| Oromo | `om` | `om` |
| Swahili | `sw` | `sw` |

Eastern Armenian uses reformed spelling and Western Armenian uses traditional spelling. Each has its own translation. Both use Armenian number, date and plural rules. Oromo uses the Qubee alphabet. Swahili uses Kiswahili Sanifu for both Kenya and Tanzania. The nine translations from Georgian through Swahili await native-speaker review.

Use the saved tag with the [CLI](cli.md). For example, `apk-shelf help list --lang hyw` shows help in Western Armenian for one command. Run `apk-shelf settings --display-language hyw` to save that choice for the desktop and CLI.

With the system language selected, Portuguese without a region uses Brazilian Portuguese. Other Portuguese regions outside Brazil use the European Portuguese wording. For Chinese, an explicit script takes precedence. Otherwise APK Shelf uses ICU to infer the script from the region. For example, `zh-CN` uses Simplified Chinese and `zh-TW` uses Traditional Chinese. The regional settings still determine number and date formats. The translations from German through Lithuanian await native-speaker review.

The Romansh translation uses Rumantsch Grischun. A Swiss Romansh system locale (`rm-CH`) selects the same translation and keeps the region for formatting. The translation is awaiting native-speaker review.

Kurmanji uses the Latin alphabet. A Kurdish system locale (`ku` or `ku-Latn`) selects Kurmanji. Choose Sorani for the right-to-left Kurdish interface, which uses kasra to help readers pronounce short *i*. Pashto uses a single written variety with short-vowel marks, including zwarakay (ٙ). Vietnamese includes vowel and tone marks. These four translations still need native-speaker review.

Serbian locales without an explicit script, such as `sr-RS`, use Cyrillic and retain the region for formatting. An explicit Latin-script preference such as `sr-Latn-RS` selects Serbian (Latin). You can also choose either script in Settings. The translations from Bulgarian through Serbian (Latin) are awaiting native-speaker review.

The general `fa` locale defaults to Iranian Persian. Select Dari for Afghan Persian. The private-use tag `fa-IR-x-tehrani` keeps the conversational translation independent of formal Iranian Persian. Its file is `messages_fa_IR_x_tehrani.properties`. Search for **Persian** to see all three. Technical names and file extensions retain their original spellings.

Search for **Arabic** to see all nine Arabic choices. An Arabic system locale such as `ar-EG` uses Modern Standard Arabic unless you choose a dialect explicitly.

| Arabic variety | Display tag | Number, date and plural locale |
| --- | --- | --- |
| Modern Standard | `ar` | `ar` |
| Egyptian | `arz` | `ar-EG` |
| Levantine | `apc` | `ar-LB` |
| Gulf | `afb` | `ar-KW` |
| Iraqi | `acm` | `ar-IQ` |
| Moroccan | `ary` | `ar-MA` |
| Algerian | `arq` | `ar-DZ` |
| Tunisian | `aeb` | `ar-TN` |
| Sudanese | `apd` | `ar-SD` |

Each variety has an independent UTF-8 message file. The optional overrides in `lang/varieties.properties` supply display names and representative formatting locales where the JVM or ICU lacks dialect data. The regional translations share technical terms. Their wording and pronunciation are drafts pending native-speaker review.

## Windows installer language

Double-click the Windows x64 MSI to use the first supported language in the current user's Windows display preferences. The installer checks specific locales and scripts before their parent languages, then tries the next preference. If none match, it uses English. For example, `fr-CA` selects French, `zh-HK` selects Traditional Chinese, `sr-Latn-RS` selects Serbian Latin and `ar-EG` selects Egyptian Arabic.

To override that choice for one installation, set the public MSI property `SHELF_LANG` to an APK Shelf language tag. Unsupported overrides fall back to English. These examples use Japanese with the wizard and Brazilian Portuguese for silent deployment. Substitute your MSI filename.

```powershell
msiexec.exe /i "APK-Shelf-Windows-x64.msi" SHELF_LANG=ja
msiexec.exe /i "APK-Shelf-Windows-x64.msi" SHELF_LANG=pt-BR ADD_TO_PATH=1 /qn
```

The override also works during repair and removal. Silent mode shows no wizard. Installation leaves APK Shelf's own display-language setting unchanged. Windows controls system prompts, Windows Installer engine diagnostics and security dialogs.

The MSI uses the same UTF-8 catalogs as the app. The build combines the `installer.*` keys with shared labels, checks the wizard references, and embeds the translations as Unicode resources. `packaging/windows/verify-msi.ps1 -Package <path>` checks the built MSI on a Windows host with the Windows Installer service available. It only invokes the language action.

## macOS installer language

Open the PKG normally to use the language preferences of macOS Installer. The welcome page, completion page and optional command-line choice use APK Shelf’s 68 catalogs. Regional aliases cover common system locale names. The package includes English fallback resources. Apple supplies the navigation buttons, authentication prompts and any system diagnostics. DMG and ZIP use Finder’s own interface.

To request a different language for one launch, place the generated helper next to the PKG and substitute the downloaded filenames.

```sh
SHELF_LANG=fr sh APK-Shelf-1.0.1-macos-arm64.pkg-language.sh APK-Shelf-1.0.1-macos-arm64.pkg
```

The helper requests a new Installer process with a temporary AppleLanguages preference. macOS controls language matching and can ignore unsupported tags. This leaves system preferences and APK Shelf’s own language unchanged. Installation scripts run separately and use the locale available in the installer environment.

The [macOS uninstaller](desktop.md#uninstall-on-macos) includes all 68 catalogs. It uses the shell locale unless you set `SHELF_LANG` or specify `--lang`, which takes precedence. For example, `bash APK-Shelf-1.0.1-macos-arm64.uninstall.sh --lang sw-KE --dry-run` previews removal in Swahili. The library deletion confirmation requires the literal word `DELETE` in every language. macOS supplies its own authorization prompts.

## Linux installer language

All five formats ship localized launcher comments and AppStream summaries and descriptions. The application name stays APK Shelf. Distribution tools and desktop environments select the language and provide their own controls. The tarball’s optional desktop integration preserves the translations. Flatpak also ships a composed catalog. The generated AppStream metadata uses the FSFAP metadata license. This applies only to the listing metadata and leaves the application’s license unspecified.

- **RPM** includes translated summaries and descriptions directly in the package header.
- **DEB** contains one English control description. For a repository, `packageDeb` also produces `*.apt-i18n.zip`. The archive contains UTF-8 index entries for APK Shelf. Merge each stanza into the corresponding `dists/<suite>/<component>/i18n/Translation-<locale>` index, replacing any old APK Shelf entry. Keep the matching `Description-md5` in the Packages indexes, regenerate compressed indexes and release checksums, and sign the updated repository. APT chooses which indexes to fetch. Opening a standalone DEB does not load the repository translations.

The tarball and Flatpak helpers read `LANGUAGE` in preference order and use the message locale from `LC_ALL`, `LC_MESSAGES` or `LANG`. The C and POSIX locales use English. Set `SHELF_LANG` on the helper command to override detection, for example `SHELF_LANG=sr-Latn sh ./install-desktop.sh`. Unsupported overrides use English. Package managers and software centers use their own locale settings.

Run `generateInstallerText` on any host to inspect the generated resources under `build/generated/installer`. The build reads the same UTF-8 catalogs as the application. Tests compare the generated translations with the source, and native CI checks the packaged resources on both architectures.

## Adding a translation

1. Copy `src/main/resources/com/smushytaco/apkshelf/lang/messages.properties` to a sibling file such as `messages_fr.properties`, `messages_pt_BR.properties` or `messages_zh_Hant.properties`. Use UTF-8 without a byte order mark. The base file is English.
2. Translate the values and keep the keys unchanged. Use ICU MessageFormat numbered arguments. Arguments can be reordered. For example, `{0,plural,one {# file} other {# files}}` chooses the form for a count, and `{0,number,0.0}` displays one decimal place. Use the plural categories your language needs and always include `other`. Keep technical data such as package names and version codes intact.
3. Run `gradlew.bat test packageDesktop` or `bash gradlew test packageDesktop`. Tests check for missing, extra or duplicate keys and malformed or incompatible placeholders. The app discovers bundles in the resource directory or packaged JAR without a language registry. It resolves regional and script variants before falling back to the base language and then English. Right-to-left languages automatically switch the layout direction.

The display choice is saved in `settings.properties`. The application keeps the JVM default locale unchanged. CLI help and diagnostics use the same language catalogs.
