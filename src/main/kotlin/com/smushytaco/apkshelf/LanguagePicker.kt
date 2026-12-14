package com.smushytaco.apkshelf

import javafx.scene.control.Button
import javafx.scene.control.ScrollPane
import javafx.scene.control.Tooltip
import javafx.scene.layout.FlowPane
import javafx.scene.layout.VBox
import java.util.*

internal fun languageLabel(locale: Locale): String {
    val language = locale.getDisplayLanguage(I18n.locale).ifBlank { tr("languages.default") }
    val qualifier = listOf(locale.getDisplayScript(I18n.locale), locale.getDisplayCountry(I18n.locale))
        .filter { it.isNotBlank() }.joinToString(", ")
    return language + (if (qualifier.isEmpty()) "" else " — $qualifier") + " (${locale.toLanguageTag()})"
}

internal class LanguageOption(val locale: Locale) {
    val tag: String = locale.toLanguageTag()
    private val label = languageLabel(locale)
    private val english = locale.getDisplayName(Locale.ENGLISH)
    private val native = locale.getDisplayName(locale)
    fun matches(query: String) = label.contains(query, true) || native.contains(query, true) || english.contains(query, true)
    override fun toString() = label
}

private val localizedChoices = mutableMapOf<Locale, List<LanguageOption>>()
private val languageChoices get() = localizedChoices.getOrPut(I18n.locale) {
    (Locale.getAvailableLocales().toList() + Locale.getISOLanguages().map { Locale.of(it) })
        .filter { it.language.isNotBlank() && it.variant.isEmpty() && !it.hasExtensions() }
        .distinctBy { it.toLanguageTag() }.map(::LanguageOption)
        .sortedBy { it.toString().lowercase() }
}

internal fun searchLanguages(text: String, omit: Collection<Locale>): List<LanguageOption> {
    val query = text.trim().replace('_', '-')
    val matches = languageChoices.filter { it.locale !in omit && it.matches(query) }
    if (query.isEmpty()) return matches
    val exact = runCatching { Locale.Builder().setLanguageTag(query).build() }.getOrNull()
    if (exact == null || exact in omit || exact.language.length !in 2..3) return matches
    val found = matches.find { it.locale == exact }
    if (found == null && '-' !in query && matches.isNotEmpty()) return matches
    // Keep a well-formed tag available even when the JDK has no regional data for it.
    return listOf(found ?: LanguageOption(exact)) + matches.filterNot { it.locale == exact }
}

private fun languageDropdown(
    controlId: String, caption: String, omit: () -> List<Locale>, choose: (Locale) -> Unit
): Button = searchDropdown(
    controlId, caption, "language", tr("languages.searchByLanguageRegionOr"),
    { searchLanguages(it, omit()) }
) { choose(it.locale) }

internal class LanguagePicker(initial: List<Locale>) : VBox(7.0) {
    private var primary = initial.first()
    private val extra = initial.drop(1).toMutableList()
    val languages get() = listOf(primary) + extra

    private val main = languageDropdown("primary-language", tr("languages.primaryLanguage"), { emptyList() }) {
        primary = it
        extra.remove(it)
        refresh()
    }
    private val add = languageDropdown("add-language", tr("languages.addADownloadLanguage"), { languages }) {
        extra.add(it)
        refresh()
    }.apply { text = tr("languages.addALanguage") }
    private val chips = FlowPane(6.0, 5.0).apply { prefWrapLength = 380.0 }
    private val scroll = ScrollPane(chips).apply {
        isFitToWidth = true
        hbarPolicy = ScrollPane.ScrollBarPolicy.NEVER
        maxHeight = 72.0
        styleClass.add("language-tags")
        managedProperty().bind(visibleProperty())
    }

    init {
        children.addAll(label(tr("languages.primaryLanguage")), main, label(tr("languages.additionalDownloadLanguages")), add, scroll)
        refresh()
    }

    private fun refresh() {
        main.text = languageLabel(primary)
        main.tooltip = Tooltip(main.text)
        chips.children.setAll(extra.map { locale ->
            action("${locale.toLanguageTag()}  ×", "language-chip") {
                extra.remove(locale)
                refresh()
            }.apply {
                accessibleText = tr("languages.removeLanguage", languageLabel(locale))
                tooltip = Tooltip(accessibleText)
            }
        })
        scroll.isVisible = extra.isNotEmpty()
        scene?.window?.sizeToScene()
    }
}
