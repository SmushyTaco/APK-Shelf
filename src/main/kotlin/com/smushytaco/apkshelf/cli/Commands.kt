@file:Suppress("kotlin:S1192")

package com.smushytaco.apkshelf.cli

import com.smushytaco.apkshelf.tr
import picocli.CommandLine
import picocli.CommandLine.Model.*
import java.util.*

internal data class Command(
    val name: String, val key: String, val usage: String = "",
    val min: Int = 0, val max: Int = min, val options: String = ""
) {
    val switches get() = options.split(' ').filter(String::isNotBlank)
    val syntax get() = (listOf(name, usage) + switches.map { "[--$it]" }).filter(String::isNotEmpty).joinToString(" ")
}

private const val MANY = Int.MAX_VALUE
private const val QUEUE = "jobs=1..8 retries=N interactive listen=NAME"
private const val TARGET = "device=ID target-languages=TAG,TAG"
private const val GLOBAL = "home=DIR lang=TAG json non-interactive yes profile=NAME guest device-profile=ID languages=TAG,TAG copy=FIELD sign-in=aas|access help version"
internal val commands = listOf(
    Command("shell", "cli.shell"),
    Command("list", "shelf.releases", options = "query=TEXT collection=NAME device=ID developer=NAME arch=ABI min-sdk=N target-sdk=N type=single|split|expansion updates=available|current|unknown refresh sort=FIELD descending"),
    Command("stats", "details.filesStorage"),
    Command("show", "details.releaseDetails", "ID...", 1, MANY, "permission=TEXT"),
    Command("versions", "versions.savedVersions", "PACKAGE", 1, options = "sort=FIELD descending"),
    Command("import", "shelf.importAndroidPackages", "PATH...", 1, MANY),
    Command("inspect", "details.releaseInformation", "APK...", 1, MANY),
    Command("contents", "details.baseApkContents", "APK|ID", 1, options = "query=TEXT sort=FIELD descending"),
    Command("extract", "details.unpacksFilesAndDecodesAndroid", "APK|ID DIR [ENTRY...]", 2, MANY),
    Command("export", "shelf.export", "ID... DIR", 2, MANY, "xapk apks apkm zip"),
    Command("collection", "shelf.setCollection", "ID... NAME", 2, MANY),
    Command("remove", "shelf.removeFromShelf", "ID...", 1, MANY),
    Command("addresses", "shelf.chooseNetworkAddress"),
    Command("share", "shelf.shareRelease", "ID", 1, options = "bind=IPv4 seconds=N forever qr=PNG terminal"),
    Command("search", "play.search", "TEXT...", 1, MANY, "page=N pages=N|all sort=FIELD descending"),
    Command("details", "play.packageDetails", "[PACKAGE...]", 0, MANY, "file=PATH sort=FIELD descending"),
    Command("purchases", "play.myPurchases", options = "offset=N sort=FIELD descending"),
    Command("history", "versions.loadHistorySharesThePackage", "PACKAGE", 1),
    Command("download", "common.download", "[PACKAGE...]", 0, MANY, "file=PATH version-code=N $QUEUE"),
    Command("updates", "common.checkUpdates", "[PACKAGE|ID...]", 0, MANY, "$TARGET sort=FIELD descending"),
    Command("update", "common.download", "[PACKAGE|ID...]", 0, MANY, "$TARGET $QUEUE"),
    Command("profiles", "profiles.savedProfiles"),
    Command("session", "play.playSession"),
    Command("profile-save", "profiles.saveSessionTitle", "NAME", 1, options = "password system startup"),
    Command("profile-delete", "profiles.deleteProfile", "NAME...", 1, MANY),
    Command("startup", "profiles.automaticSignIn", "[NAME]", 0, 1, "off"),
    Command("play-devices", "play.googlePlayDevice", options = "query=TEXT"),
    Command("play-languages", "play.playLanguages", options = "query=TEXT"),
    Command("devices", "devices.findDevices"),
    Command("install", "devices.installFromShelf", "ID... SERIAL", 2, MANY),
    Command("open", "devices.openOnDevice", "SERIAL URL", 2),
    Command("screenshot", "devices.saveScreenshot", "SERIAL PNG", 2),
    Command("qr", "devices.qrCode", "TEXT [PNG]", 1, 2, "terminal"),
    Command("icon", "common.application", "ID PNG", 2, options = "size=PX"),
    Command("artwork", "play.aboutThisApp", "PACKAGE DIR", 2, options = "icon screenshots"),
    Command("queue", "nav.downloads", "NAME [status|add|pause|resume|cancel|retry|limit|clear|quit] [ARG...]", 1, MANY),
    Command("install-cli", "common.apply", options = "bin=DIR shell=bash|zsh|fish"),
    Command("uninstall-cli", "common.remove", options = "bin=DIR shell=bash|zsh|fish"),
    Command("languages", "settings.displayLanguage", options = "query=TEXT"),
    Command("settings", "nav.settings", options = "shelf=DIR exports=DIR jobs=1..8 adb=PATH display-language=TAG reset"),
    Command("completion", "cli.completion", "bash|zsh|fish|powershell", 1),
    Command("help", "cli.help", "[COMMAND]", 0, 1)
).associateBy { it.name }

internal class Arguments(args: Array<String>, private val parent: Arguments? = null) {
    private fun spec(name: String, switches: List<String>, positional: Boolean): CommandSpec {
        val spec = CommandSpec.create().name(name)
        for (switch in switches) {
            val names = when (val key = switch.substringBefore('=')) {
                "help" -> arrayOf("--help", "-h")
                "version" -> arrayOf("--version", "-V")
                else -> arrayOf("--$key")
            }
            val builder = OptionSpec.builder(names)
            if ('=' in switch) builder.type(String::class.java).arity("1")
            else builder.type(Boolean::class.java).arity("0")
            spec.addOption(builder.build())
        }
        if (positional) spec.addPositional(PositionalParamSpec.builder().index("0..*")
            .arity("0..*").type(Array<String>::class.java).build())
        return spec
    }

    private val root = run {
        val globals = GLOBAL.split(' ')
        val model = spec("apk-shelf", globals, false)
        for (cmd in commands.values) model.addSubcommand(cmd.name, spec(cmd.name, globals + cmd.switches, true))
        CommandLine(model).setExpandAtFiles(false).setTrimQuotes(false).parseArgs(*args)
    }
    private val sub = root.subcommand()
    val name = sub?.commandSpec()?.name() ?: "help"
    val words = sub?.matchedPositionalValue<Array<String>>(0, emptyArray())?.toList().orEmpty()
    val help = has("help") || name == "help"
    val json: Boolean = has("json") || parent?.json == true
    val unattended: Boolean = json || has("non-interactive") || parent?.unattended == true
    fun has(key: String) = root.hasMatchedOption("--$key") || sub?.hasMatchedOption("--$key") == true
    operator fun get(key: String): String? = sub?.matchedOptionValue<String>("--$key", null)
        ?: root.matchedOptionValue<String>("--$key", null) ?: if (key == "home" || key == "lang") parent?.get(key) else null

    fun number(key: String, range: IntRange = 1..Int.MAX_VALUE): Int? = get(key)?.let { raw ->
        raw.toIntOrNull()?.takeIf { it in range } ?: invalid("--$key")
    }

    fun validate() {
        if (has("version")) return
        val cmd = commands.getValue(name)
        if ((!help || name == "help") && words.size !in cmd.min..cmd.max) invalid(cmd.syntax)
        if (has("profile") && has("guest")) invalid("--profile / --guest")
        if (has("sign-in") && (unattended || has("guest") || has("profile") ||
                get("sign-in") !in listOf("aas", "access"))) invalid("--sign-in")
        if (name == "shell" && !help && (parent != null || has("copy") || has("yes"))) invalid("shell")
        if (has("refresh") && get("updates") !in listOf("current", "available", "unknown")) invalid("--updates")
        if (has("descending") && !has("sort")) invalid("--descending")
        if (has("forever") && has("seconds")) invalid("--forever")
        if (has("terminal") && json) invalid("--terminal")
        if (has("interactive") && unattended) invalid("--interactive")
        number("jobs", 1..8)
        number("retries", 0..10)
        if (get("home")?.isBlank() == true) invalid("--home")
        for (key in GLOBAL.split(' ').map { it.substringBefore('=') }) {
            if (root.hasMatchedOption("--$key") && sub?.hasMatchedOption("--$key") == true) invalid("--$key")
        }
    }

    fun manual(): String = buildString {
        val topic = if (name == "help") words.firstOrNull() else name
        val items = if (topic == null) commands.values else listOf(commands[topic] ?: invalid("help"))
        appendLine("APK Shelf  ·  apk-shelf [--help] [--version]")
        appendLine("  --home DIR     ${tr("settings.libraryFolder")}")
        appendLine("  --lang TAG     ${tr("settings.displayLanguage")}")
        appendLine("  --json         JSON (stdout) + --non-interactive")
        appendLine("  --non-interactive   ${tr("cli.unattended")}")
        appendLine("  --yes          ${tr("common.ok")}  (remove, profile-delete)")
        appendLine("  --profile NAME ${tr("profiles.savedProfile")}")
        appendLine("  --copy FIELD    ${tr("details.copy", "FIELD")}")
        appendLine("  --sign-in aas|access    ${tr("play.signIn")}")
        appendLine("  --guest        ${tr("play.guestSession")}")
        appendLine("  --device-profile ID   ${tr("play.googlePlayDevice")}  (play-devices)")
        appendLine("  --languages TAG,TAG   ${tr("play.playLanguages")}  (en-US,fr-FR)")
        for (cmd in items) {
            appendLine()
            appendLine("  apk-shelf ${cmd.syntax}")
            val subject = when (cmd.name) {
                "install-cli", "uninstall-cli" -> "  apk-shelf · PATH"
                "artwork" -> "  PNG · Google Play"
                "icon" -> "  PNG · ${tr("nav.shelf")}"
                else -> ""
            }
            appendLine("    ${tr(cmd.key)}$subject")
        }
        if (topic == "shell") {
            appendLine("    session --sign-in aas|access  ·  ${tr("play.signIn")}")
            appendLine("    session --guest  ·  ${tr("play.guestSession")}")
            appendLine("    exit | quit  ·  ${tr("common.close")}")
        }
        if (topic == "list") {
            appendLine("    --refresh    ${tr("common.checkUpdates")}")
            appendLine("    ${tr("filters.checkUpdatesRefreshesDeveloperNames")}")
            appendLine("    --arch none       ${tr("filters.noNativeLibraries")}")
            appendLine("    --device unknown  ${tr("shelf.noRecordedPlayDevice")}")
            appendLine("    --min-sdk unknown | --target-sdk unknown  ${tr("common.unknown")}")
        }
        if (topic == "export" || topic == "extract") appendLine("    DIR = default    ${tr("settings.exportFolder")}")
        if (topic == "profile-save" || topic == "session") {
            appendLine("    ${tr("play.signIn")}   APK_SHELF_EMAIL + (APK_SHELF_AAS_TOKEN | APK_SHELF_PLAY_ACCESS_TOKEN)")
            appendLine("    ${tr("profiles.profilePassword")}   APK_SHELF_PROFILE_PASSWORD")
            appendLine("    ${tr("profiles.deviceAccess")}  (--system)")
        }
        if (topic == "settings") appendLine("    ${tr("settings.reset")}  --shelf default | --exports default | --adb default | --display-language default")
        if (topic in listOf("download", "update", "queue")) appendLine(queueHelp())
        if (topic in listOf("updates", "update")) appendLine("    ${tr("versions.eachUpdateUsesTheDevice")}")
    }.trimEnd()
}

internal fun completion(shell: String): String {
    val globals = GLOBAL.split(' ').map { "--" + it.substringBefore('=') }
    val names = commands.keys.joinToString(" ")
    val opts = (globals + commands.values.flatMap { c -> c.switches.map { "--" + it.substringBefore('=') } }).distinct()
    val all = "$names ${opts.joinToString(" ")}"
    return when (shell.lowercase(Locale.ROOT)) {
        "bash" -> "complete -o default -W '$all' apk-shelf"
        "zsh" -> $$"#compdef apk-shelf\n_apk_shelf() { local -a suggestions; suggestions=($$all); compadd -- \"${suggestions[@]}\" || _files; }\ncompdef _apk_shelf apk-shelf"
        "fish" -> "complete -c apk-shelf -n '__fish_use_subcommand' -a '$names'\n" +
            opts.joinToString("\n") { "complete -c apk-shelf -l ${it.removePrefix("--")}" }
        "powershell" -> "Register-ArgumentCompleter -Native -CommandName apk-shelf,apk-shelf.exe -ScriptBlock {\n" +
                $$"  param($wordToComplete, $commandAst, $cursorPosition)\n" +
                $$"  '$$all'.Split(' ') | Where-Object { $_.StartsWith($wordToComplete, [StringComparison]::OrdinalIgnoreCase) }\n}"
        else -> invalid(commands.getValue("completion").syntax)
    }
}
