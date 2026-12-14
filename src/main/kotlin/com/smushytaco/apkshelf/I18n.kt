package com.smushytaco.apkshelf

import com.ibm.icu.text.MessageFormat
import com.ibm.icu.util.ULocale
import com.smushytaco.apkshelf.platform.DesktopPlatform
import javafx.css.PseudoClass
import javafx.geometry.NodeOrientation
import javafx.scene.Node
import java.net.JarURLConnection
import java.nio.file.Path
import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.*
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

private const val bundleBase = "com.smushytaco.apkshelf.lang.messages"
private val propertiesOnly = ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES)

private val varieties = Properties().apply {
    requireNotNull(I18n::class.java.getResourceAsStream("${assets}lang/varieties.properties"))
        .reader(Charsets.UTF_8).use { load(it) }
}

private fun Locale.variety(field: String) = varieties.getProperty("${toLanguageTag()}.$field")
    ?: varieties.getProperty("$language.$field").takeIf { field == "format" }

private fun Locale.nativeLabel() = variety("native")
    ?: getDisplayName(this).replaceFirstChar { it.titlecase(this) }

private val pronunciationMarks = Regex("[\\p{M}ـ\\u200c\\u200d]")
private fun String.searchForm() = Normalizer.normalize(this, Normalizer.Form.NFD)
    .replace(pronunciationMarks, "").replace('ي', 'ی').replace('ك', 'ک').lowercase(Locale.ROOT)

// ResourceBundle strips private-use subtags. Try the selected variety before its regional parent.
private fun candidates(locale: Locale): List<Locale> {
    val parents: List<Locale> = propertiesOnly.getCandidateLocales(bundleBase, locale)
    // Use regional Portuguese wording without changing the user's number and date formats.
    val regional = if (locale.language == "pt") {
        Locale.forLanguageTag(if (locale.country in setOf("", "BR")) "pt-BR" else "pt-PT")
    } else null
    return buildList {
        if (locale.getExtension('x') != null) add(locale)
        addAll(parents.dropLast(1))
        if (regional != null && regional !in parents) add(regional)
        add(Locale.ROOT)
    }
}

// Discover siblings of the English bundle in Gradle's resource directory and the packaged JAR.
internal object I18n {
    private val english = Locale.ENGLISH
    val supported: List<Locale> by lazy {
        val resource = bundleBase.replace('.', '/') + ".properties"
        val url = requireNotNull(javaClass.classLoader.getResource(resource))
        val names = when (val connection = url.openConnection()) {
            is JarURLConnection -> {
                val prefix = resource.substringBeforeLast('/') + "/"
                connection.jarFile.entries().asSequence().map { it.name }
                    .filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.toList()
            }
            else -> Path.of(url.toURI()).parent.listDirectoryEntries("messages_*.properties").map { it.name }
        }
        @Suppress("kotlin:S5843")
        val file = Regex("messages_([a-z]{2,3}(?:_[A-Z][a-z]{3})?(?:_(?:[A-Z]{2}|[0-9]{3}))?(?:_x_[a-z0-9]{1,8})?)\\.properties")
        (listOf(english) + names.mapNotNull { name ->
            file.matchEntire(name)?.let { Locale.forLanguageTag(it.groupValues[1].replace('_', '-')) }
        }).distinct().sortedBy { it.nativeLabel().searchForm() }
    }

    internal class Catalog(val locale: Locale) {
        // ICU has no plural rules for several individual language tags.
        val formatLocale = locale.variety("format")?.let(Locale::forLanguageTag) ?: locale
        // Keep each layer separate so an inherited English sentence still uses English plural rules.
        private val layers = candidates(locale).mapNotNull { candidate ->
            val name = if (candidate.getExtension('x') != null) bundleBase + "_" + candidate.toLanguageTag().replace('-', '_')
                else propertiesOnly.toBundleName(bundleBase, candidate)
            val path = propertiesOnly.toResourceName(name, "properties")
            javaClass.classLoader.getResourceAsStream(path)?.reader(Charsets.UTF_8)?.use {
                (if (candidate == Locale.ROOT && locale.language != "en") english else formatLocale) to PropertyResourceBundle(it)
            }
        }
        val orientation = if (ULocale.forLocale(formatLocale).isRightToLeft) NodeOrientation.RIGHT_TO_LEFT
            else NodeOrientation.LEFT_TO_RIGHT

        fun message(key: String, args: Array<out Any?>): String {
            val [format, bundle] = layers.firstOrNull { it.second.containsKey(key) }
                ?: error("Missing translation key $key")
            val pattern = bundle.getString(key)
            return if (args.isEmpty()) pattern else MessageFormat(pattern, format).format(args)
        }
    }

    @Volatile private var current = Catalog(english)
    val locale get() = current.formatLocale
    val orientation get() = current.orientation

    private val windows = PseudoClass.getPseudoClass("windows")
    private val vocalized = PseudoClass.getPseudoClass("vocalized")
    fun applyLayout(root: Node) {
        root.nodeOrientation = orientation
        root.pseudoClassStateChanged(windows, DesktopPlatform.current == DesktopPlatform.WINDOWS)
        root.pseudoClassStateChanged(vocalized, locale.language in setOf("ar", "he", "ur", "fa", "ps", "ckb"))
    }

    fun resolve(tag: String?, system: Locale = Locale.getDefault(Locale.Category.DISPLAY)): Locale {
        val requested = tag?.let(Locale::forLanguageTag) ?: system
        if (requested.language == "zh" && requested.script.isEmpty()) {
            val script = ULocale.addLikelySubtags(ULocale.forLocale(requested)).script
            return Locale.Builder().setLocale(requested).setScript(script).build()
        }
        if (candidates(requested).any { it in supported }) return requested
        if (requested.language == "sr" && requested.script.isEmpty()) {
            return Locale.Builder().setLocale(requested).setScript("Cyrl").build()
        }
        if (requested.language == "ku" && requested.script in setOf("", "Latn")) {
            return Locale.forLanguageTag("kmr")
        }
        if (requested.language == "fa") return Locale.forLanguageTag(
            if (requested.country == "AF") "fa-AF" else "fa-IR"
        )
        return english
    }

    // Keep JVM defaults unchanged. Play sessions and technical identifiers have their own rules.
    fun select(tag: String?) {
        current = Catalog(resolve(tag))
    }

    fun message(key: String, args: Array<out Any?>) = current.message(key, args)
}

internal fun tr(key: String, vararg args: Any?) = I18n.message(key, args)

internal fun localDate(instant: Instant, time: Boolean = false): String {
    val formatter = if (time) DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        else DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    return formatter.withLocale(I18n.locale).withZone(ZoneId.systemDefault()).format(instant)
}

internal fun bytes(size: Long): String = when {
    size >= 1L shl 30 -> tr("size.gb", size / 1073741824.0)
    size >= 1L shl 20 -> tr("size.mb", size / 1048576.0)
    size <= 0 -> tr("size.kb", 0)
    else -> tr("size.kb", (size / 1024).coerceAtLeast(1))
}

internal class DisplayLanguage(val locale: Locale?) {
    val tag = locale?.toLanguageTag()
    private val label = locale?.let {
        val native = it.nativeLabel()
        val english = it.variety("english") ?: it.getDisplayName(Locale.ENGLISH)
        val names = if (native.equals(english, ignoreCase = true)) native else "$native — $english"
        "$names ($tag)"
    }

    override fun toString() = label ?: tr("settings.systemLanguage")

    fun matches(text: String): Boolean {
        val query = text.trim().replace('_', '-').searchForm()
        return query in toString().searchForm() || locale?.getDisplayName(I18n.locale)?.searchForm()?.contains(query) == true
    }
}
