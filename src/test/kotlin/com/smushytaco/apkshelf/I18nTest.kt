package com.smushytaco.apkshelf

import com.ibm.icu.text.MessageFormat
import com.ibm.icu.text.MessagePattern
import javafx.geometry.NodeOrientation
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Instant
import java.util.*
import kotlin.io.path.*

class I18nTest {
    private val folder = Path.of("src/main/resources/com/smushytaco/apkshelf/lang")
    private fun entries(file: Path): Map<String, String> {
        val properties = object : Properties() {
            override fun put(key: Any, value: Any): Any? {
                check(!containsKey(key)) { "Duplicate key $key in $file" }
                return super.put(key, value)
            }
        }
        file.bufferedReader().use { properties.load(it) }
        return properties.stringPropertyNames().associateWith { properties.getProperty(it) }
    }

    // The same argument may be repeated or reordered, including inside plural branches.
    private fun signature(text: String): Map<Int, Boolean> {
        val pattern = MessagePattern(text)
        val types = mutableMapOf<Int, Boolean>()
        for (i in 0 until pattern.countParts()) {
            if (pattern.getPartType(i) != MessagePattern.Part.Type.ARG_START) continue
            val id = pattern.getPart(i + 1)
            require(id.type == MessagePattern.Part.Type.ARG_NUMBER)
            val numeric = when (pattern.getPart(i).argType) {
                MessagePattern.ArgType.NONE -> false
                MessagePattern.ArgType.PLURAL -> true
                MessagePattern.ArgType.SIMPLE -> {
                    require(pattern.getSubstring(pattern.getPart(i + 2)) == "number")
                    true
                }
                else -> error("Unsupported placeholder in $text")
            }
            types[id.value] = numeric || types[id.value] == true
        }
        require(types.keys == (0 until types.size).toSet())
        return types
    }

    @Test fun translationsAreCompleteAndHaveValidIcuPatterns() {
        val original = entries(folder.resolve("messages.properties"))
        val seen = mutableSetOf<Locale>()
        for (path in folder.listDirectoryEntries("messages*.properties")) {
            val tag = path.nameWithoutExtension.removePrefix("messages").removePrefix("_").replace('_', '-')
            val locale = if (tag.isEmpty()) Locale.ENGLISH else Locale.forLanguageTag(tag)
            assertTrue(seen.add(locale), "Duplicate locale in $path")
            assertTrue(locale in I18n.supported, "Not discoverable: $path")
            val translated = entries(path)
            val catalog = I18n.Catalog(locale)
            assertEquals(emptySet<String>(), original.keys - translated.keys, "Missing keys in $path")
            assertEquals(emptySet<String>(), translated.keys - original.keys, "Unknown keys in $path")
            for ([key, text] in translated) {
                try {
                    require(text.isNotBlank())
                    val expected = signature(original.getValue(key))
                    require(expected == signature(text)) { "Changed argument indexes or types" }
                    val formatter = MessageFormat(text, catalog.formatLocale)
                    for (n in listOf(0, 1, 2, 5, 11, 21, 101)) {
                        val args = Array<Any>(expected.size) { if (expected.getValue(it)) n else "example" }
                        require(formatter.format(args).isNotBlank())
                    }
                } catch (e: Exception) {
                    throw AssertionError("Invalid translation in ${path.name} for $key", e)
                }
            }
        }
        assertEquals(seen, I18n.supported.toSet())
    }

    @Test
    fun displayLanguagesKeepTheirCatalogAcrossSettingsAndRegionalFallback(@TempDir temp: Path) {
        val names = mapOf(
            "ka-GE" to "ქართული", "mk-MK" to "македонски", "hy-AM" to "Արևելահայերեն",
            "hyw-LB" to "Արեւմտահայերէն", "am-ET" to "አማርኛ", "ti-ER" to "ትግርኛ",
            "ml-IN" to "മലയാളം", "om-ET" to "Afaan Oromoo", "sw-KE" to "Kiswahili", "sw-TZ" to "Kiswahili"
        )
        for ((region, name) in names) {
            val system = Locale.forLanguageTag(region)
            val tag = system.language
            val choice = DisplayLanguage(I18n.supported.single { it.toLanguageTag() == tag })
            assertTrue(choice.matches(name), tag)
            Settings(displayLanguage = choice.tag).save(temp)
            val saved = I18n.resolve(Settings.load(temp).displayLanguage)
            assertEquals(choice.locale, saved)
            assertEquals(system, I18n.resolve(null, system))
            val bundle = entries(folder.resolve("messages_$tag.properties"))
            for (locale in listOf(saved, system)) {
                val catalog = I18n.Catalog(locale)
                assertEquals(if (tag == "hyw") Locale.forLanguageTag("hy") else locale, catalog.formatLocale)
                for (key in listOf("nav.settings", "cli.help", "installer.finished")) {
                    assertEquals(bundle.getValue(key), catalog.message(key, emptyArray()), "$locale $key")
                }
                val pattern = bundle.getValue("common.installing")
                assertEquals(pattern.replace("{0}", "demo.apk"), catalog.message("common.installing", arrayOf("demo.apk")), tag)
            }
        }
    }

    @Test fun arabicVarietiesHaveVocalizedTextAndUseArabicPluralRules() {
        val tags = listOf("ar", "arz", "apc", "afb", "acm", "ary", "arq", "aeb", "apd")
        val english = entries(folder.resolve("messages.properties"))
        val technical = setOf("nav.play", "common.number", "downloads.percent", "downloads.speed",
            "play.rating", "play.resultCount", "play.extra", "filters.api", "size.kb", "size.mb", "size.gb")
        val words = Regex("[ء-يً-ْگڨپ]{2,}")
        val marks = Regex("[ً-ْ]")
        val names = mutableSetOf<String>()
        for (tag in tags) {
            val locale = Locale.forLanguageTag(tag)
            assertTrue(locale in I18n.supported)
            assertEquals(locale, I18n.resolve(tag))
            val option = DisplayLanguage(locale)
            assertTrue(names.add(option.toString().substringBefore(" — ")))
            assertTrue(option.matches("Arabic") && option.matches(tag))
            val catalog = I18n.Catalog(locale)
            assertEquals(NodeOrientation.RIGHT_TO_LEFT, catalog.orientation)
            val rules = com.ibm.icu.text.PluralRules.forLocale(catalog.formatLocale)
            assertEquals(listOf("zero", "one", "two", "few", "many", "other"),
                listOf(0, 1, 2, 5, 11, 100).map { rules.select(it.toDouble()) }, tag)
            for ([key, text] in entries(folder.resolve("messages_$tag.properties"))) {
                if (key in technical) continue
                assertNotEquals(english.getValue(key), text, "$tag $key")
                assertTrue(marks.containsMatchIn(text), "$tag $key")
                for (word in words.findAll(text)) {
                    assertTrue(marks.containsMatchIn(word.value), "$tag $key ${word.value}")
                }
                if (english.getValue(key).contains(",plural,")) {
                    for (category in rules.keywords) assertTrue("$category {" in text, "$tag $key $category")
                }
            }
        }
        assertTrue(DisplayLanguage(Locale.forLanguageTag("arz")).matches("المصرية"))
        val standard = I18n.Catalog(Locale.forLanguageTag("ar"))
        val regional = I18n.Catalog(I18n.resolve(null, Locale.forLanguageTag("ar-EG")))
        assertEquals(standard.message("nav.shelf", emptyArray()), regional.message("nav.shelf", emptyArray()))
    }

    @Test fun vocalizedLanguagesAndTajikRoundTrip(@TempDir temp: Path) {
        val searches = mapOf(
            "he" to "עברית", "ur" to "اردو", "dcc" to "دکنی", "fa-IR" to "فارسی",
            "fa-AF" to "دری", "fa-IR-x-tehrani" to "تهرون", "tg" to "тоҷикӣ"
        )
        val english = entries(folder.resolve("messages.properties"))
        val technical = setOf("nav.play", "size.kb", "size.mb", "size.gb", "common.number",
            "downloads.percent", "play.rating", "play.resultCount", "play.extra", "filters.api")
        for ([tag, search] in searches) {
            val locale = Locale.forLanguageTag(tag)
            assertTrue(locale in I18n.supported)
            val choice = DisplayLanguage(locale)
            assertTrue(choice.matches(search), tag)
            assertTrue(choice.matches(tag), tag)
            Settings(displayLanguage = choice.tag).save(temp)
            val restored = I18n.resolve(Settings.load(temp).displayLanguage)
            assertEquals(locale, restored)
            val catalog = I18n.Catalog(restored)
            assertEquals(if (tag == "tg") NodeOrientation.LEFT_TO_RIGHT else NodeOrientation.RIGHT_TO_LEFT,
                catalog.orientation, tag)
            val bundle = entries(folder.resolve("messages_" + tag.replace('-', '_') + ".properties"))
            val script = when (tag) {
                "he" -> Regex("[א-ת][\\u05b0-\\u05c7]")
                "tg" -> Regex("\\p{IsCyrillic}")
                else -> Regex("\\p{IsArabic}[\\u064b-\\u0652]")
            }
            for ((key, value) in bundle) {
                assertEquals(value, catalog.message(key, emptyArray()), "$tag $key lookup")
                if (key in technical) continue
                assertNotEquals(english.getValue(key), value, "$tag $key")
                assertTrue(script.containsMatchIn(value), "$tag $key")
            }
            for (n in listOf(0, 1, 2, 5)) {
                val text = catalog.message("shelf.installed", arrayOf<Any>(n, "Pixel 9a"))
                assertTrue("Pixel 9a" in text && '{' !in text, "$tag $text")
            }
        }
        assertEquals("fa-IR", I18n.resolve("fa").toLanguageTag())
        assertEquals("fa-AF", I18n.resolve(null, Locale.forLanguageTag("fa-AF")).toLanguageTag())
        assertEquals("ur-IN", I18n.Catalog(I18n.resolve("dcc")).formatLocale.toLanguageTag())
        assertEquals("fa-IR", I18n.Catalog(I18n.resolve("fa-IR-x-tehrani")).formatLocale.toLanguageTag())
        assertTrue(DisplayLanguage(I18n.resolve("fa-IR")).matches("فارسي"))
    }

    @Test fun kurdishPashtoAndVietnameseDisplayLanguages(@TempDir temp: Path) {
        val searches = mapOf("kmr" to "Kurmanci", "ckb" to "سۆرانی", "ps" to "پښتو", "vi" to "tieng viet")
        val english = entries(folder.resolve("messages.properties"))
        val technical = setOf("nav.play", "size.kb", "size.mb", "size.gb", "common.number",
            "downloads.percent", "play.rating", "play.resultCount", "play.extra", "filters.api")
        for ([tag, search] in searches) {
            Settings(displayLanguage = tag).save(temp)
            val locale = I18n.resolve(Settings.load(temp).displayLanguage)
            assertEquals(tag, locale.toLanguageTag())
            val option = DisplayLanguage(locale)
            assertTrue(option.matches(search) && option.matches(tag), option.toString())
            val catalog = I18n.Catalog(locale)
            val rtl = tag == "ps" || tag == "ckb"
            assertEquals(if (rtl) NodeOrientation.RIGHT_TO_LEFT else NodeOrientation.LEFT_TO_RIGHT,
                catalog.orientation, tag)
            for ([key, text] in entries(folder.resolve("messages_$tag.properties"))) {
                assertEquals(text, catalog.message(key, emptyArray()), "$tag $key")
                if (key !in technical) assertNotEquals(english.getValue(key), text, "$tag $key")
                if (tag == "ps" && text.any { it in 'ء'..'ی' } && key !in technical)
                    assertTrue(text.any { it in 'َ'..'ْ' || it == '\u0659' }, key)
            }
            assertNotEquals(catalog.message("devices.available", arrayOf(0)),
                catalog.message("devices.available", arrayOf(1)))
            for (count in listOf(1, 3)) {
                assertTrue("Pixel" in catalog.message("shelf.installed", arrayOf<Any>(count, "Pixel")))
            }
        }
        assertEquals("kmr", I18n.resolve(null, Locale.forLanguageTag("ku-Latn-TR")).language)
        assertEquals("ckb", I18n.resolve("ckb-IQ").language)
        assertEquals("ku-Latn", I18n.Catalog(I18n.resolve("kmr")).formatLocale.toLanguageTag())
        assertTrue("ِ" in I18n.Catalog(I18n.resolve("ckb")).message("nav.settings", emptyArray()))
    }

    @Test fun europeanCatalogsUseLocalNamesAndPluralForms(@TempDir temp: Path) {
        val names = mapOf("bg" to "български", "sr-Cyrl" to "српски", "hr" to "hrvatski",
            "sk" to "slovenčina", "ca" to "català", "sq" to "shqip")
        for ([tag, name] in names) {
            Settings(displayLanguage = tag).save(temp)
            val locale = I18n.resolve(Settings.load(temp).displayLanguage)
            assertEquals(tag, locale.toLanguageTag())
            val option = DisplayLanguage(locale)
            assertTrue(option.matches(name) && option.matches(tag), option.toString())
            assertTrue(option.matches(locale.getDisplayLanguage(Locale.ENGLISH)))
            val catalog = I18n.Catalog(locale)
            assertEquals(NodeOrientation.LEFT_TO_RIGHT, catalog.orientation)
            for ((key, value) in entries(folder.resolve("messages_${tag.replace('-', '_')}.properties"))) {
                assertEquals(value, catalog.message(key, emptyArray()), "$tag $key")
            }
            assertFalse(catalog.message("devices.available", arrayOf(0)).contains('0'))
            for (n in listOf(1, 2, 5, 11, 21, 22)) {
                assertTrue("Pixel" in catalog.message("shelf.installed", arrayOf<Any>(n, "Pixel")))
            }
        }
        fun files(tag: String) = listOf(1, 2, 5, 11, 21).map { n ->
            I18n.Catalog(I18n.resolve(tag)).message("details.files", arrayOf(n))
        }
        assertEquals(listOf("1 súbor", "2 súbory", "5 súborov", "11 súborov", "21 súborov"), files("sk-SK"))
        assertEquals(listOf("1 datoteka", "2 datoteke", "5 datoteka", "11 datoteka", "21 datoteka"), files("hr"))
        assertEquals(listOf("1 датотека", "2 датотеке", "5 датотека", "11 датотека", "21 датотека"), files("sr-RS"))
        assertEquals("sr-Cyrl-RS", I18n.resolve(null, Locale.forLanguageTag("sr-RS")).toLanguageTag())
        assertEquals("sr-Cyrl", I18n.resolve("sr").toLanguageTag())
        assertEquals("sr-Latn-RS", I18n.resolve("sr-Latn-RS").toLanguageTag())
        assertEquals(files("sr-Latn"), files("sr-Latn-RS"))
        assertEquals("Moja polica", I18n.Catalog(I18n.resolve("sr-Latn-RS")).message("nav.shelf", emptyArray()))
        assertEquals("Моја полица", I18n.Catalog(I18n.resolve("sr-RS")).message("nav.shelf", emptyArray()))
    }

    @Test fun swissRomanshUsesTheRomanshCatalog() {
        val swiss = Locale.forLanguageTag("rm-CH")
        assertEquals(swiss, I18n.resolve(null, swiss))
        val catalog = I18n.Catalog(I18n.resolve("rm-CH"))
        assertEquals("Mia biblioteca", catalog.message("nav.shelf", emptyArray()))
        assertEquals(listOf("0 datotecas", "1 datoteca", "2 datotecas"),
            listOf(0, 1, 2).map { catalog.message("details.files", arrayOf(it)) })
    }

    @Test fun additionalCatalogsAreSelectableAndKeepPlayLanguages(@TempDir temp: Path) {
        val play = PlayStore(locale = Locale.US, additionalLocales = listOf(Locale.FRANCE))
        val names = mapOf("th" to "ไทย", "bn" to "বাংলা", "cs" to "čeština", "ro" to "română",
            "hu" to "magyar", "el" to "ελληνικά", "sv" to "svenska", "da" to "dansk",
            "nb" to "norsk", "fi" to "suomi", "ms" to "melayu", "fil" to "filipino", "sr-Latn" to "srpski",
            "rm" to "rumantsch", "de" to "Deutsch", "fr" to "francais", "it" to "italiano",
            "pt-BR" to "Brasil", "pt-PT" to "Portugal", "ru" to "русский",
            "zh-Hans" to "简体", "zh-Hant" to "繁體", "ja" to "日本語", "ko" to "한국어",
            "hi" to "हिन्दी", "tr" to "Türkçe", "id" to "Indonesia", "pl" to "polski",
            "nl" to "Nederlands", "uk" to "українська", "lt" to "lietuvių")
        val before = Locale.getDefault()
        try {
            for ([tag, name] in names) {
                Settings(displayLanguage = tag).save(temp)
                I18n.select(Settings.load(temp).displayLanguage)
                val locale = Locale.forLanguageTag(tag)
                assertEquals(locale, I18n.locale)
                val option = DisplayLanguage(locale)
                assertTrue(option.matches(tag) && option.matches(name), option.toString())
                assertTrue(option.matches(locale.getDisplayLanguage(Locale.ENGLISH)), option.toString())
                assertEquals(NodeOrientation.LEFT_TO_RIGHT, I18n.orientation)
                val texts = entries(folder.resolve("messages_${tag.replace('-', '_')}.properties"))
                for ([key, text] in texts) assertEquals(text, tr(key), "$tag $key")
                for (n in listOf(0, 1, 2, 4, 5, 11, 19, 20, 21, 101)) {
                    assertTrue("Pixel" in tr("shelf.installed", n, "Pixel"))
                    assertTrue(tr("details.files", n).any(Char::isDigit))
                }
                assertEquals("en-US,fr-FR", play.target.tags)
                assertEquals(before, Locale.getDefault())
            }
            val bengali = DisplayLanguage(Locale.forLanguageTag("bn"))
            assertTrue(bengali.matches("Bengali") && bengali.matches("Bangla"))
            I18n.select("cs-CZ")
            assertEquals(listOf("1 soubor", "2 soubory", "5 souborů"),
                listOf(1, 2, 5).map { tr("details.files", it) })
            I18n.select("ro-RO")
            assertEquals(listOf("1 fișier", "2 fișiere", "20 de fișiere"),
                listOf(1, 2, 20).map { tr("details.files", it) })
        } finally { I18n.select("en") }
    }

    @Test fun applicationKeysExistInEnglish() {
        val original = entries(folder.resolve("messages.properties"))
        val literal = Regex("""\btr\("([^"]+)"""")
        val source = Path.of("src/main/kotlin/com/smushytaco/apkshelf")
        for (file in source.listDirectoryEntries("*.kt")) {
            for (match in literal.findAll(file.readText())) {
                assertTrue(match.groupValues[1] in original, "${file.name} uses ${match.value}")
            }
        }
        (Installation.entries + UpdateState.entries).forEach { assertTrue(it.toString().isNotBlank()) }
    }

    @Test fun localizedFileCountsUseTheCorrectIntegerForms() {
        fun files(tag: String): List<String> {
            val catalog = I18n.Catalog(I18n.resolve(tag))
            return listOf(1, 2, 5, 11, 21, 22).map { catalog.message("details.files", arrayOf(it)) }
        }
        assertEquals(listOf("1 failas", "2 failai", "5 failai", "11 failų", "21 failas", "22 failai"), files("lt-LT"))
        assertEquals(listOf("1 plik", "2 pliki", "5 plików", "11 plików", "21 plików", "22 pliki"), files("pl-PL"))
        assertEquals(listOf("1 файл", "2 файла", "5 файлов", "11 файлов", "21 файл", "22 файла"), files("ru-RU"))
        assertEquals(listOf("1 файл", "2 файли", "5 файлів", "11 файлів", "21 файл", "22 файли"), files("uk-UA"))
    }

    @Test fun regionalTranslationsRespectScriptAndFormatting() {
        fun message(tag: String, key: String): String {
            val locale = Locale.forLanguageTag(tag)
            val catalog = I18n.Catalog(I18n.resolve(null, locale))
            assertEquals(locale.country, catalog.formatLocale.country)
            return catalog.message(key, emptyArray())
        }
        for (tag in listOf("pt", "pt-BR")) assertEquals("Arquivo", message(tag, "details.file"))
        for (tag in listOf("pt-PT", "pt-AO", "pt-MZ")) assertEquals("Ficheiro", message(tag, "details.file"))
        for (tag in listOf("zh", "zh-CN", "zh-SG", "zh-Hans-TW")) {
            assertEquals("设置", message(tag, "nav.settings"))
        }
        for (tag in listOf("zh-TW", "zh-HK", "zh-MO", "zh-Hant-CN")) {
            assertEquals("設定", message(tag, "nav.settings"))
        }
    }

    @Test fun systemLanguageRegionAndEnglishFallback() {
        val mexico = Locale.forLanguageTag("es-MX")
        assertEquals(mexico, I18n.resolve(null, mexico))
        assertEquals(Locale.ENGLISH, I18n.resolve("en", mexico))
        assertEquals(Locale.ENGLISH, I18n.resolve(null, Locale.forLanguageTag("zz-ZZ")))
        val arabic = I18n.Catalog(Locale.forLanguageTag("ar"))
        assertEquals(NodeOrientation.RIGHT_TO_LEFT, arabic.orientation)
        val fallback = I18n.Catalog(Locale.forLanguageTag("zz"))
        assertEquals("2 files", fallback.message("details.files", arrayOf(2)))
        assertEquals("Mi biblioteca", I18n.Catalog(mexico).message("nav.shelf", emptyArray()))
    }

    @Test fun displayLanguageUsesNativeAndEnglishNamesWithOneTag() {
        assertEquals("English (en)", DisplayLanguage(Locale.ENGLISH).toString())
        assertEquals("Español — Spanish (es)", DisplayLanguage(Locale.forLanguageTag("es")).toString())
        val regional = Locale.forLanguageTag("pt-BR")
        val option = DisplayLanguage(regional)
        assertTrue(option.toString().contains(regional.getDisplayName(regional), ignoreCase = true))
        assertTrue(option.toString().contains(regional.getDisplayName(Locale.ENGLISH)))
        assertTrue(option.toString().endsWith("(pt-BR)"))
        assertTrue(option.matches("PT_br"))
        assertTrue(option.matches("Brasil"))
        assertTrue(option.matches("Brazil"))
        assertEquals(tr("settings.systemLanguage"), DisplayLanguage(null).toString())
    }

    @Test fun changingDisplayLanguageLeavesPlayAndJvmAlone(@TempDir temp: Path) {
        val previous = Locale.getDefault()
        val play = PlayStore(locale = Locale.US, additionalLocales = listOf(Locale.FRANCE))
        val target = play.target
        try {
            I18n.select("en-US")
            val day = localDate(Instant.EPOCH)
            assertEquals("1 file", tr("details.files", 1))
            assertEquals("2 files", tr("details.files", 2))
            Settings(displayLanguage = "es").save(temp)
            I18n.select(Settings.load(temp).displayLanguage)
            assertEquals("1 archivo", tr("details.files", 1))
            assertEquals("2 archivos", tr("details.files", 2))
            assertEquals("1,5 MB", bytes(1572864))
            assertNotEquals(day, localDate(Instant.EPOCH))
            assertTrue(DisplayLanguage(Locale.forLanguageTag("es")).matches("español"))
            assertTrue(DisplayLanguage(Locale.forLanguageTag("es")).matches("spanish"))
            assertEquals("en-US,fr-FR", play.target.tags)
            assertEquals(target, play.target)
            assertEquals(previous, Locale.getDefault())
            Settings().save(temp)
            assertNull(Settings.load(temp).displayLanguage)
        } finally { I18n.select("en") }
    }
}
