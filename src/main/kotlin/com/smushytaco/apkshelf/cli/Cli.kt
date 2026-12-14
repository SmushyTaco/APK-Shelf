@file:Suppress("kotlin:S1192")

package com.smushytaco.apkshelf.cli

import com.smushytaco.apkshelf.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import picocli.CommandLine
import java.io.IOException
import java.io.PrintStream
import java.nio.file.*
import java.sql.SQLException
import kotlin.system.exitProcess

fun main(args: Array<String>): Unit = exitProcess(Cli().execute(args))

internal class Failure(val status: Int, override val message: String) : RuntimeException(message)
internal fun invalid(field: String = ""): Nothing = throw Failure(2, "${tr("cli.invalid")} $field  ·  apk-shelf --help")
internal fun missing(item: String): Nothing = throw Failure(3, "${tr("common.noMatches")}  $item")

@Serializable
internal data class CliError(val code: Int, val message: String, val item: String?)

@Serializable
internal data class CliResponse(val ok: Boolean, val code: Int, val command: String,
                                val data: List<ResultRow>, val errors: List<CliError>)

private val controls = Regex("[\\p{Cc}\\u202a-\\u202e]")
internal fun clean(value: String) = controls.replace(value, " ")

internal class Output(private val out: PrintStream, private val err: PrintStream, var json: Boolean) {
    private val errors = mutableListOf<CliError>()
    private var sort: String? = null
    private var descending = false
    private var copy: String? = null
    private var writeClipboard: (String) -> Unit = ::copyText
    fun configure(a: Arguments, clipboard: (String) -> Unit) {
        sort = a["sort"]?.let { sortKey(a.name, it) }
        descending = a.has("descending")
        copy = a["copy"]?.also { if (it.isBlank() || a.name in listOf("help", "completion", "remove",
            "profile-delete", "queue", "install-cli", "uninstall-cli")) invalid("--copy") }
        writeClipboard = clipboard
    }
    private val rows = mutableListOf<ResultRow>()
    private var printed = false
    var detailed = false
    private var successes = 0
    fun row(fields: ResultRow) {
        successes++
        if (json || sort != null || copy != null) rows.add(fields) else printRow(fields, successes > 1)
    }
    private fun printRow(row: ResultRow, separate: Boolean) {
        val fields = row.columns()
        when {
            detailed -> {
                if (separate) out.println()
                for ((key, value) in fields) out.println("  ${heading(key)}    ${human(value, key)}")
            }
            else -> out.println(fields.entries.joinToString("\t") { human(it.value, it.key) })
        }
    }
    fun text(value: String) {
        if (json) row(TextResult(value)) else out.println(value)
    }
    fun progress(value: String) {
        if (!json) err.println(value.lineSequence().joinToString("\n", transform = ::clean))
    }
    fun error(code: Int, message: String, item: String? = null) {
        errors.add(CliError(code, message, item))
        if (!json) err.println(clean(listOfNotNull(item, message).joinToString("  ·  ")))
    }
    fun failure(e: Exception, item: String? = null) {
        when (e) {
            is Failure -> error(e.status, e.message, item)
            is InvalidPathException -> error(2, tr("cli.invalidPath"), item)
            is CommandLine.ParameterException -> error(2, "${tr("cli.invalid")}  ·  apk-shelf --help", item)
            is NoSuchFileException -> error(3, tr("common.noMatches"), item ?: e.file)
            is IOException, is SQLException -> error(6, tr("app.apkShelfCouldntOpen", item ?: (e as? FileSystemException)?.file ?: tr("details.file")))
            is CancellationException -> error(130, tr("common.cancelled"), item)
            is IllegalArgumentException, is IllegalStateException -> error(1, e.message ?: tr("app.actionFailed"), item)
            else -> error(1, tr("app.couldntFinishThisAction"), item)
        }
    }
    fun finish(command: String): Int {
        if (!printed) {
            sort?.let { rows.sortByColumn(it, descending) }
            if (!json) rows.forEachIndexed { i, fields -> printRow(fields, i > 0) }
            copy?.let { key ->
                val values = rows.mapNotNull { row ->
                    when (val value = row.columns()[key]) {
                        null, JsonNull -> null
                        is JsonPrimitive -> value.content
                        is JsonArray -> value.joinToString(System.lineSeparator()) { human(it) }
                        else -> human(value)
                    }
                }
                when {
                    values.isEmpty() && errors.isEmpty() -> error(3, tr("common.noMatches"), key)
                    values.size != rows.size -> error(2, tr("cli.invalid"), "--copy $key")
                    values.isNotEmpty() && errors.isEmpty() -> try {
                        writeClipboard(values.joinToString(System.lineSeparator()))
                    } catch (_: Exception) {
                        error(1, tr("details.couldntCopy", key))
                    }
                }
            }
        }
        val codes = errors.map { it.code }.distinct()
        val code = when {
            codes.isEmpty() -> 0
            successes > 0 || codes.size > 1 -> 8
            else -> codes.single()
        }
        if (json && !printed) {
            val result = CliResponse(code == 0, code, command, rows, errors)
            out.write((responseJson.encodeToString(result) + "\n").encodeToByteArray())
        }
        out.flush()
        printed = true
        return code
    }
}

// Redirected Windows streams can use a legacy code page even with a UTF-8 default charset.
// Keep the console's own encoding on an interactive terminal and write portable UTF-8 to pipes.
internal fun terminal() = System.console()?.takeIf { it.isTerminal }
private fun cliStream(stream: PrintStream) =
    if (terminal() == null) PrintStream(stream, true, Charsets.UTF_8) else stream

internal class Cli(
    private val base: Path = Settings.home,
    private val out: PrintStream = cliStream(System.out), private val err: PrintStream = cliStream(System.err),
    private val env: (String) -> String? = System::getenv,
    private val reader: java.io.BufferedReader? = null,
    private val dispatchers: AppDispatchers = AppDispatchers(),
    private val clipboard: (String) -> Unit = ::copyText
) {
    fun execute(args: Array<String>): Int = execute(args, null)

    private fun shell(input: Arguments, output: Output, settings: Settings): Int {
        val state = ShellState(input, reader ?: if (terminal() == null) System.`in`.bufferedReader() else null)
        if (listOf("sign-in", "profile", "guest", "device-profile", "languages").any(input::has))
            runBlocking { Invocation(input, output, base, settings, env, state, dispatchers).play() }
        if (!input.unattended && terminal() != null)
            output.progress("APK Shelf  ·  ${tr("cli.shell")}  ·  help / exit")
        var status = 0
        while (true) {
            val line = state.read("apk-shelf> ") ?: break
            val parts = try { splitCommand(line) } catch (e: Failure) {
                val error = Output(out, err, input.json)
                error.failure(e)
                status = error.finish("shell")
                continue
            }
            if (parts.isEmpty()) continue
            if (parts.size == 1 && parts[0] in listOf("quit", "exit")) break
            val result = execute(parts, state)
            if (result != 0) status = result
        }
        return status
    }

    private fun execute(args: Array<String>, shell: ShellState?): Int {
        val flags = args.takeWhile { it != "--" }
        val output = Output(out, err, "--json" in flags || shell?.options?.json == true)
        var name = "apk-shelf"
        try {
            val settings = Settings.load(base)
            val lang = flags.firstOrNull { it.startsWith("--lang=") }?.substringAfter('=')
                ?: flags.indexOf("--lang").takeIf { it >= 0 }?.let { flags.getOrNull(it + 1) }
            I18n.select(lang ?: shell?.options?.get("lang") ?: settings.displayLanguage)
            val input = Arguments(args, shell?.options)
            output.json = input.json
            name = input.name
            input.validate()
            if (!input.help && !input.has("version")) output.configure(input, clipboard)
            input["lang"]?.let { I18n.select(displayTag(it)) }
            when {
                input.has("version") -> output.text("APK Shelf 1.0.0")
                input.help -> output.text(input.manual())
                name == "shell" -> return this.shell(input, output, settings)
                else -> runBlocking { Invocation(input, output, base, settings, env, shell, dispatchers).run() }
            }
        } catch (e: Exception) {
            output.failure(e)
        }
        return output.finish(name)
    }
}

internal fun displayTag(value: String) = I18n.supported.firstOrNull {
    it.toLanguageTag().equals(value.replace('_', '-'), true)
}?.toLanguageTag() ?: invalid("TAG  ·  apk-shelf languages")

internal class Invocation(
    val a: Arguments, val output: Output, val base: Path, val settings: Settings,
    val env: (String) -> String?, val shell: ShellState? = null,
    val dispatchers: AppDispatchers = AppDispatchers()
) {
    val words get() = a.words
    private var fallback = false
    val library by lazy {
        val explicit = a["home"]?.let { Path.of(it) }
        val configured = settings.shelf
        val opened = when {
            explicit != null -> Library(explicit)
            configured == null || configured == base -> Library(base)
            shell?.useDefault == true -> { fallback = true; Library(base) }
            else -> try {
                if (!Files.isDirectory(configured) || !Files.isWritable(configured)) throw IOException()
                Library(configured).also { it.all() }
            } catch (_: Exception) {
                val console = if (a.unattended) null else terminal()
                if (console == null || !ask(console, "${tr("app.libraryUnavailable")}  ·  $configured  ·  ${tr("app.openDefaultLibrary")}"))
                    throw Failure(6, "${tr("app.libraryUnavailable")}  ·  $configured  ·  --home \"$base\"")
                output.progress(tr("app.usingTheDefaultLibrary"))
                fallback = true
                shell?.useDefault = true
                Library(base)
            }
        }
        shell?.bind(opened.root)
        opened
    }
    val home get() = library.root
    fun startupProfile(): String? {
        val saved = profiles
        return if (fallback) null else saved.startupName()
    }
    private val releases by lazy { library.all().associateBy { it.id } }
    fun release(id: String) = releases[id] ?: missing(id)
    val profiles by lazy { Profiles(home) }
    val query get() = a["query"].orEmpty().trim()

    fun confirm(label: String) {
        if (a.has("yes")) return
        val console = if (a.unattended) null else terminal()
        if (console == null) invalid("--yes")
        if (!ask(console, "$label  ${words.joinToString(", ")}"))
            throw Failure(130, tr("common.cancelled"))
    }

    inline fun <T> batch(items: List<T>, action: (T) -> Unit) {
        for (item in items.distinct()) try {
            action(item)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            output.failure(e, item.toString())
        }
    }

    suspend fun run() {
        if (a.name in setOf("remove", "import", "download", "update")) shell?.lastCheck = null
        output.detailed = a.name in setOf("stats", "settings", "show", "inspect", "details", "session", "startup")
        when (a.name) {
            "completion" -> output.text(completion(words.single()))
            "settings" -> manageSettings()
            "icon", "artwork" -> artwork()
            "queue" -> queueClient()
            "install-cli", "uninstall-cli" -> integrate()
            "languages" -> I18n.supported.map(::DisplayLanguage).filter { it.matches(query) }
                .forEach { output.row(LanguageResult(it.tag, it.toString())) }
            "play-languages" -> searchLanguages(query, emptyList()).forEach { output.row(LanguageResult(it.tag, it.toString())) }
            "play-devices" -> playDevices.filter { it.toString().contains(query, true) }
                .forEach { (val id, val name) -> output.row(DeviceResult(id, name)) }
            "profiles", "profile-save", "profile-delete", "startup", "session" -> account()
            "search", "details", "history", "purchases", "download", "updates", "update" -> catalog()
            "share", "addresses", "qr", "devices", "screenshot", "open", "install" -> device()
            else -> shelf()
        }
    }

    private fun manageSettings() {
        (val shelf, val exports, val simultaneous, val adb, val displayLanguage) = if (a.has("reset")) Settings() else settings
        fun path(key: String, previous: Path?): Path? {
            val value = a[key] ?: return previous
            return if (value == "default") null else Path.of(value).toAbsolutePath().normalize()
        }
        val language = a["display-language"]?.let { if (it == "default") null else displayTag(it) }
        val updated = Settings(path("shelf", shelf), path("exports", exports),
            a.number("jobs", 1..8) ?: simultaneous, path("adb", adb),
            if (a.has("display-language")) language else displayLanguage
        )
        if (updated != settings) {
            val root = updated.shelf ?: base
            if (root != (settings.shelf ?: base)) validateShelf(root, settings.shelf ?: base)
            updated.save(base)
            if (updated.shelf != settings.shelf) { shell?.useDefault = false; shell?.store = null }
        }
        output.row(SettingsResult((updated.shelf ?: base).toString(), updated.exports?.toString() ?: exportDirectory()?.toString(),
            updated.simultaneous, updated.adb?.toString(), updated.displayLanguage))
    }
}
