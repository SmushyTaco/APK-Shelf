package com.smushytaco.apkshelf.packaging

import java.io.File
import java.security.MessageDigest
import java.util.*

// POSIX locale names supported by desktop entries, gettext and package managers.
private fun locales(tag: String) = when (tag) {
    "sr-Cyrl" -> listOf("sr", "sr_RS", "sr@cyrillic")
    "sr-Latn" -> listOf("sr@latin", "sr_RS@latin", "sr@latn")
    "zh-Hans" -> listOf("zh_CN", "zh_SG", "zh")
    "zh-Hant" -> listOf("zh_TW", "zh_HK", "zh_MO")
    "fa-IR-x-tehrani" -> listOf("fa_IR@tehrani", "fa@tehrani")
    "fa-IR" -> listOf("fa_IR", "fa")
    "fa-AF" -> listOf("fa_AF", "prs")
    "pt-PT" -> listOf("pt_PT", "pt")
    "kmr" -> listOf("kmr", "ku", "ku_TR")
    "ckb" -> listOf("ckb", "ku_IQ", "ku@arabic")
    "nb" -> listOf("nb", "no")
    "fil" -> listOf("fil", "tl")
    "he" -> listOf("he", "iw")
    "ka" -> listOf("ka", "ka_GE")
    "mk" -> listOf("mk", "mk_MK")
    "hy" -> listOf("hy", "hy_AM")
    "hyw" -> listOf("hyw", "hyw_LB")
    "am" -> listOf("am", "am_ET")
    "ti" -> listOf("ti", "ti_ER")
    "ml" -> listOf("ml", "ml_IN")
    "om" -> listOf("om", "om_ET")
    "sw" -> listOf("sw", "sw_KE", "sw_TZ")
    "arz" -> listOf("arz", "ar_EG")
    "acm" -> listOf("acm", "ar_IQ")
    "apd" -> listOf("apd", "ar_SD")
    "aeb" -> listOf("aeb", "ar_TN")
    "arq" -> listOf("arq", "ar_DZ")
    "ary" -> listOf("ary", "ar_MA")
    "apc" -> listOf("apc", "ar_LB", "ar_SY", "ar_JO", "ar_PS")
    "afb" -> listOf("afb", "ar_AE", "ar_QA", "ar_KW", "ar_BH")
    else -> listOf(tag.replace('-', '_'))
}

private fun String.xml() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
private fun Properties.line(key: String) = requireNotNull(getProperty(key)) { "Missing $key" }.also {
    require(it.isNotBlank() && it.none { c -> c.isISOControl() || c in "{}" }) { "Invalid $key" }
}
private val Properties.summary get() = line("distribution.summary")
private val Properties.description get() = line("distribution.description")

private fun page(tag: String, title: String, intro: String, body: String): String {
    val direction = when (tag.substringBefore('-')) {
        "acm", "aeb", "afb", "apc", "apd", "ar", "arq", "ary", "arz", "ckb", "dcc", "fa", "he", "ps", "ur" -> "rtl"
        else -> "ltr"
    }
    return """
        <!doctype html>
        <html lang="$tag" dir="$direction">
        <head><meta charset="utf-8"/><title>APK Shelf</title>
        <style>body{font:14px -apple-system,Helvetica,sans-serif;line-height:1.55;margin:16px}
        h1{font-size:22px}strong{font-size:16px}</style></head>
        <body><h1>${title.xml()}</h1><strong>${intro.xml()}</strong><p>${body.xml()}</p>
        <p dir="ltr"><code>/Applications/APK Shelf.app</code></p></body></html>
    """.trimIndent() + "\n"
}

private fun File.emit(text: String) {
    parentFile.mkdirs()
    writeText(text.replace("\r\n", "\n"))
}

@Suppress("kotlin:S1192")
fun main(args: Array<String>) {
    val lang = File(args[0])
    val packaging = File(args[1])
    val output = File(args[2])
    val appId = args[3]
    val catalogs = lang.listFiles()!!.filter { it.name.startsWith("messages") && it.extension == "properties" }
    val wizardSource = packaging.resolve("windows/wizard.xml.in")
    require(output.name == "installer" && output.parentFile.name == "generated")
    check(output.deleteRecursively())
    val translations = catalogs.associate { file ->
        val locale = file.nameWithoutExtension.removePrefix("messages").removePrefix("_")
            .replace('_', '-').ifEmpty { "en" }
        require(locale.matches(Regex("[a-zA-Z0-9-]+")))
        locale to Properties().apply { file.reader(Charsets.UTF_8).use { load(it) } }
    }.toSortedMap()
    fun String.quoted() = "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    fun String.sh() = "'" + replace("'", "'\\''") + "'"
    val posix = sortedMapOf<String, String>()
    val aliases = mutableMapOf("pt-latn-br" to "pt-BR", "fa-arab-af" to "fa-AF", "ku-arab" to "ckb")
    for (tag in translations.keys) {
        aliases[tag.lowercase()] = tag
        for (locale in locales(tag)) {
            check(posix.put(locale, tag) == null) { "Ambiguous locale $locale" }
            aliases[locale.replace('_', '-').lowercase()] = tag
        }
    }
    // productbuild can keep any of a translation's .lproj names. Record the
    // catalog tag first, followed by its equivalent macOS language tags.
    val macNames = translations.keys.associateWith { tag ->
        buildSet {
            add(tag)
            for (name in locales(tag)) {
                if ('@' !in name) add(Locale.forLanguageTag(name.replace('_', '-')).toLanguageTag())
            }
        }
    }
    output.resolve("mac-locales.txt").emit(macNames.values.joinToString("\n", postfix = "\n") { it.joinToString(" ") })
    for ([locale, strings] in translations) {
        val title = strings.getProperty("cli.addPath").replace("{0}", "apk-shelf").replace("{1}", "/usr/local/bin")
        val detail = strings.getProperty("cli.terminal").replace("{0}", "apk-shelf")
        val welcome = page(locale, "APK Shelf", strings.summary, strings.description)
        val conclusion = page(locale, strings.line("installer.finished"), "APK Shelf", strings.line("distribution.launch"))
        val labels = "\"CLI_TITLE\" = ${title.quoted()};\n\"CLI_DESCRIPTION\" = ${detail.quoted()};\n"
        // Only the HTML pages have unlocalized fallbacks. English labels live in en.lproj.
        val mac = output.resolve("mac")
        if (locale == "en") {
            mac.resolve("welcome.html").emit(welcome)
            mac.resolve("conclusion.html").emit(conclusion)
        }
        for (name in macNames.getValue(locale)) {
            val folder = mac.resolve("$name.lproj")
            folder.resolve("Localizable.strings").emit(labels)
            folder.resolve("welcome.html").emit(welcome)
            folder.resolve("conclusion.html").emit(conclusion)
        }
    }
    linux(output.resolve("linux"), packaging.resolve("linux/apk-shelf.spec.in"), appId, posix.mapValues { translations.getValue(it.value) })
    // Compile the MSI's labels as data, separate from executable wizard markup.
    val fields = translations.getValue("en").stringPropertyNames().filter { it.startsWith("installer.") }.sorted()
    val shared = linkedMapOf("Cancel" to "common.cancel", "Ok" to "common.ok", "Yes" to "cli.yes", "No" to "cli.no",
        "Retry" to "downloads.retry", "Failed" to "app.actionFailed", "Cancelled" to "common.cancelled", "Ready" to "app.ready",
        "Close" to "common.close", "Install" to "shelf.install", "Path" to "cli.addPath", "Remove" to "common.remove",
        "Folder" to "details.storageFolder")
    val keys = fields.map { "S" + it.substringAfter('.').replaceFirstChar(Char::uppercase) } + shared.keys.map { "S$it" }
    require(keys.toSet().size == keys.size && keys.all { it.matches(Regex("S[A-Za-z]+")) })
    val required = Regex("""\[(S[A-Z][A-Za-z]*)]""").findAll(wizardSource.readText()).map { it.groupValues[1] }.toSet()
    check(required == keys.toSet()) { "Unknown or unused MSI labels: ${required - keys.toSet()} / ${keys - required}" }
    fun wide(values: List<String>) = values.joinToString(", ") { "L" + it.quoted() }
    val resources = buildString {
        appendLine("static const WCHAR *const keys[] = {${wide(keys)}};")
        appendLine("struct Catalog { const WCHAR *tag; const WCHAR *strings[${keys.size}]; };")
        appendLine("static const struct Catalog catalogs[] = {")
        for ([tag, strings] in translations) {
            require(fields.toSet() == strings.stringPropertyNames().filter { it.startsWith("installer.") }.toSet()) {
                "Incomplete MSI translation: $tag"
            }
            val labels = fields.map { strings.getProperty(it) } + shared.map { [key, id] ->
                val raw = requireNotNull(strings.getProperty(id))
                when (key) {
                    "Install" -> raw.removeSuffix("…").removeSuffix("...")
                    "Path" -> raw.replace("{0}", "apk-shelf").replace("{1}", "PATH")
                    else -> raw
                }
            }
            require(labels.none { it.isBlank() || it.any { c -> c.isISOControl() || c in "{}" } }) { "Invalid MSI text for $tag" }
            appendLine("    {L\"$tag\", {${wide(labels)}}},")
        }
        appendLine("};")
    }
    output.resolve("windows/languages.h").emit(resources)

    val cases = aliases.entries.sortedByDescending { it.key.length }.joinToString("\n") { [key, tag] ->
        "            $key|$key-*) printf '%s' '$tag'; return ;;"
    }
    val resolver = packaging.resolve("locale.sh").readText().replace("            # LANGUAGE_CASES", cases)
    for (name in listOf("linux/flatpak-cli.sh", "linux/install-desktop.sh", "macos/preinstall.sh",
        "macos/open-installer.sh", "macos/uninstall.sh")) {
        val template = packaging.resolve(name)
        val source = template.readText()
        val messages = Regex("shelf_message ([a-zA-Z.]+)").findAll(source).map { it.groupValues[1] }.distinct().toList()
        require("# Source-tree fallback" in source && "# INSTALLER_MESSAGES" in source)
        val helper = buildString {
            appendLine(resolver)
            if (name == "macos/open-installer.sh") {
                appendLine($$"case \"$shelf_lang\" in")
                for ([tag, names] in macNames) {
                    val languages = (names + "en").joinToString(",", "(", ")") { it.quoted() }
                    appendLine("    $tag) shelf_languages=${languages.sh()} ;;")
                }
                appendLine("esac")
            }
            if (messages.isNotEmpty()) {
                appendLine("shelf_message() {")
                appendLine($$"    case \"$1:$shelf_lang\" in")
                for (key in messages) {
                    for ([locale, strings] in translations) {
                        val text = requireNotNull(strings.getProperty(key)).replace("{1}", "PATH")
                        val format = text.replace("%", "%%").replace("{0}", "%s") + "\\n"
                        val arg = if ("{0}" in text) $$" \"$2\"" else ""
                        appendLine("        $key:$locale) printf ${format.sh()}$arg ;;")
                    }
                }
                appendLine("    esac")
                appendLine("}")
            }
        }
        output.resolve(template.name).emit(source.substringBefore("# Source-tree fallback") + helper +
            source.substringAfter("# INSTALLER_MESSAGES"))
    }
}

@Suppress("kotlin:S4790")
private fun linux(dir: File, spec: File, id: String, strings: Map<String, Properties>) {
    val en = strings.getValue("en")
    val translated = strings - "en"
    fun String.desktop() = replace("\\", "\\\\")
    dir.resolve("$id.desktop").emit(buildString {
        appendLine("[Desktop Entry]")
        appendLine("Type=Application")
        appendLine("Name=APK Shelf")
        appendLine("Comment=${en.summary.desktop()}")
        translated.forEach { [locale, p] -> appendLine("Comment[$locale]=${p.summary.desktop()}") }
        appendLine("Exec=apk-shelf")
        appendLine("Icon=$id")
        appendLine("Terminal=false")
        appendLine("Categories=Utility;")
    })
    dir.resolve("$id.metainfo.xml").emit(buildString {
        appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        appendLine("""<component type="desktop-application">""")
        appendLine("  <id>$id</id>")
        appendLine("  <metadata_license>FSFAP</metadata_license>")
        appendLine("  <name>APK Shelf</name>")
        appendLine("  <summary>${en.summary.xml()}</summary>")
        translated.forEach { [locale, p] ->
            appendLine("""  <summary xml:lang="$locale">${p.summary.xml()}</summary>""")
        }
        appendLine("  <description>")
        appendLine("    <p>${en.description.xml()}</p>")
        translated.forEach { [locale, p] ->
            appendLine("""    <p xml:lang="$locale">${p.description.xml()}</p>""")
        }
        appendLine("  </description>")
        appendLine("""  <launchable type="desktop-id">$id.desktop</launchable>""")
        appendLine("  <provides><binary>apk-shelf</binary></provides>")
        appendLine("  <categories><category>Utility</category></categories>")
        appendLine("</component>")
    })

    fun String.rpm() = replace("%", "%%")
    val summaries = buildString {
        appendLine("Summary: ${en.summary.rpm()}")
        translated.forEach { [locale, p] -> appendLine("Summary($locale): ${p.summary.rpm()}") }
    }
    val descriptions = buildString {
        appendLine("%description")
        appendLine(en.description.rpm())
        translated.forEach { [locale, p] -> appendLine("\n%description -l $locale\n${p.description.rpm()}") }
    }
    dir.resolve("apk-shelf.spec").emit(spec.readText().replace("# SUMMARIES", summaries.trimEnd())
        .replace("# DESCRIPTIONS", descriptions.trimEnd()))

    // APT joins translations on the exact indented English description, including its final LF.
    fun Properties.debian() = "$summary\n $description\n"
    dir.resolve("description").emit("Description: ${en.debian()}")
    val md5 = MessageDigest.getInstance("MD5").digest(en.debian().toByteArray()).toHexString()
    for ([locale, p] in strings) {
        dir.resolve("i18n/Translation-$locale").emit(
            "Package: apk-shelf\nDescription-md5: $md5\nDescription-$locale: ${p.debian()}\n")
    }
}
