package com.smushytaco.apkshelf

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import java.security.MessageDigest
import java.util.*
import javax.xml.parsers.DocumentBuilderFactory

class InstallerResourcesTest {
    private val generated = File("build/generated/installer")
    private val linux = generated.resolve("linux")
    private val id = "com.smushytaco.apkshelf"
    private val regions = listOf("ka_GE", "mk_MK", "hy_AM", "hyw_LB", "am_ET", "ti_ER", "ml_IN", "om_ET", "sw_KE", "sw_TZ")
    private val catalogs = File("src/main/resources/com/smushytaco/apkshelf/lang").listFiles()!!
        .filter { it.name.startsWith("messages") && it.extension == "properties" }
        .associate { file ->
            val tag = file.nameWithoutExtension.removePrefix("messages").trimStart('_').replace('_', '-').ifEmpty { "en" }
            tag to Properties().apply { file.reader(Charsets.UTF_8).use { load(it) } }
        }

    @Test fun macInstallerKeepsEnglishLabelsInTheLocaleFolderAndFallbackPagesAtTheRoot() {
        val mac = generated.resolve("mac")
        val english = mac.resolve("en.lproj")
        assertFalse(mac.resolve("Localizable.strings").exists())
        assertTrue(english.resolve("Localizable.strings").isFile)
        for (page in listOf("welcome.html", "conclusion.html")) {
            assertEquals(english.resolve(page).readText(), mac.resolve(page).readText())
        }
    }

    @Test fun macUsesModernLanguageCodesAndPreservesRegionalVariants() {
        val mac = generated.resolve("mac")
        assertTrue(mac.resolve("he.lproj/Localizable.strings").isFile)
        assertFalse(mac.resolve("iw.lproj").exists())
        assertTrue("iw|iw-*)" in generated.resolve("preinstall.sh").readText())
        assertEquals(mac.resolve("arz.lproj/welcome.html").readText(), mac.resolve("ar-EG.lproj/welcome.html").readText())
    }

    @Test fun macInstallerCoversEveryCatalogWhenProductbuildKeepsOnlyAliases() {
        val groups = generated.resolve("mac-locales.txt").readLines().map { it.split(' ') }
        assertEquals(catalogs.keys.sorted(), groups.map { it.first() })
        for (region in regions) {
            val group = groups.single { it.first() == region.substringBefore('_') }
            assertTrue(region.replace('_', '-') in group, region)
        }
        val mac = generated.resolve("mac")
        val folders = mac.listFiles()!!.filter { it.isDirectory }.map { it.nameWithoutExtension }
        assertEquals(folders.sorted(), groups.flatten().sorted())

        // Folder names omitted by both Mac runners. Serbian Latin must remain separate.
        val retained = folders - setOf("kmr", "sr-Cyrl", "no", "tl")
        val helper = generated.resolve("open-installer.sh").readText()
        for (names in groups) {
            val tag = names.first()
            val installed = names.filter { it in retained }
            assertTrue(installed.isNotEmpty(), tag)
            val preferences = (names + "en").distinct().joinToString(",") { "\"$it\"" }
            assertTrue("$tag) shelf_languages='($preferences)'" in helper, tag)
            for (name in installed) {
                for (file in listOf("Localizable.strings", "welcome.html", "conclusion.html")) {
                    assertEquals(mac.resolve("$tag.lproj/$file").readText(), mac.resolve("$name.lproj/$file").readText(), name)
                }
            }
        }
    }

    @Test fun localizedPagesAndHelpersCoverEveryCatalog() {
        assertTrue(catalogs.size >= 68)
        val helpers = listOf("flatpak-cli.sh", "preinstall.sh", "install-desktop.sh", "open-installer.sh", "uninstall.sh")
            .map { generated.resolve(it).readText() }
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        for ([tag, strings] in catalogs) {
            val folder = generated.resolve("mac/$tag.lproj")
            fun page(name: String): Element {
                val html = folder.resolve("$name.html").readText().substringAfter("<!doctype html>")
                val root = xml.parse(html.byteInputStream()).documentElement
                assertEquals(tag, root.getAttribute("lang"))
                return root
            }
            val intro = page("welcome")
            assertTrue(intro.textContent.contains(strings.getProperty("distribution.summary")), tag)
            assertTrue(intro.textContent.contains(strings.getProperty("distribution.description")), tag)
            val conclusion = page("conclusion")
            assertTrue(conclusion.textContent.contains(strings.getProperty("distribution.launch")), tag)
            assertTrue(conclusion.textContent.contains(strings.getProperty("installer.finished")), tag)
            if (tag in listOf("he", "ur", "ar", "arz", "fa-AF", "ckb", "ps")) assertEquals("rtl", intro.getAttribute("dir"))
            val labels = folder.resolve("Localizable.strings").readText()
            assertTrue("CLI_TITLE" in labels && "CLI_DESCRIPTION" in labels && "/usr/local/bin" in labels, tag)
            for (script in helpers) {
                assertTrue("${tag.lowercase()}|${tag.lowercase()}-*)" in script, tag)
                assertFalse("# INSTALLER_MESSAGES" in script)
                assertFalse('\r' in script)
            }
            assertTrue("cli.existing:$tag)" in helpers[0] && "cli.existing:$tag)" in helpers[1], tag)
        }
    }

    @Test
    fun uninstallerIncludesEveryLocalizedPromptAndQuotesItAsData() {
        val script = generated.resolve("uninstall.sh").readText()
        val template = File("packaging/macos/uninstall.sh").readText()
        val keys = Regex("shelf_message ([a-zA-Z.]+)").findAll(template).map { it.groupValues[1] }.toSet()
        assertTrue(keys.containsAll(listOf("uninstall.preview", "uninstall.keep", "uninstall.confirm",
            "shelf.thisDeletesTheArchivedFiles", "profiles.savedProfiles", "installer.finished")))
        assertFalse(script.contains("Source-tree fallback"))
        for ((tag, strings) in catalogs) {
            assertTrue("DELETE" in strings.getProperty("uninstall.confirm"), tag)
            for (key in keys) {
                val value = strings.getProperty(key).replace("%", "%%").replace("'", "'\\''")
                assertTrue("$key:$tag) printf '$value\\n' ;;" in script, "$tag $key")
            }
        }
    }

    @Test fun allLinuxMetadataMatchesTheCatalogs() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(linux.resolve("$id.metainfo.xml"))
        fun translations(element: String): Map<String, String> {
            val nodes = doc.getElementsByTagName(element)
            return (0 until nodes.length).associate {
                val node = nodes.item(it) as Element
                node.getAttribute("xml:lang").ifEmpty { "en" } to node.textContent
            }.also { assertEquals(nodes.length, it.size) }
        }
        val summaries = translations("summary")
        val descriptions = translations("p")
        val desktop = linux.resolve("$id.desktop").readLines()
        val spec = linux.resolve("apk-shelf.spec").readText()
        val original = linux.resolve("description").readText().removePrefix("Description: ")
        val digest = MessageDigest.getInstance("MD5").digest(original.toByteArray()).toHexString()
        assertEquals(summaries.keys, descriptions.keys)
        assertEquals(summaries.size, linux.resolve("i18n").listFiles()!!.size)
        val exceptions = mapOf("zh-Hans" to "zh_CN", "zh-Hant" to "zh_TW", "sr-Latn" to "sr@latin",
            "sr-Cyrl" to "sr", "fa-IR-x-tehrani" to "fa_IR@tehrani")
        for ([tag, strings] in catalogs) {
            val locale = exceptions[tag] ?: tag.replace('-', '_')
            assertEquals(strings.getProperty("distribution.summary"), summaries[locale], tag)
            assertEquals(strings.getProperty("distribution.description"), descriptions[locale], tag)
        }
        for ([locale, summary] in summaries) {
            val description = descriptions.getValue(locale)
            val en = locale == "en"
            val key = if (en) "Comment" else "Comment[$locale]"
            assertTrue("$key=$summary" in desktop, locale)
            val rpm = if (en) "Summary" else "Summary($locale)"
            val header = if (en) "%description" else "%description -l $locale"
            assertTrue("$rpm: ${summary.replace("%", "%%")}\n" in spec, locale)
            assertTrue("$header\n${description.replace("%", "%%")}\n" in spec, locale)
            val text = "$summary\n $description\n"
            if (en) assertEquals(text, original)
            assertEquals("Package: apk-shelf\nDescription-md5: $digest\nDescription-$locale: $text\n",
                linux.resolve("i18n/Translation-$locale").readText(), locale)
        }
        assertEquals(summaries["arz"], summaries["ar_EG"])
        assertEquals(summaries["zh_TW"], summaries["zh_HK"])
        assertEquals(summaries["sr@latin"], summaries["sr_RS@latin"])
        for (region in regions) {
            val tag = region.substringBefore('_')
            assertEquals(summaries.getValue(tag), summaries[region], region)
            assertEquals(descriptions.getValue(tag), descriptions[region], region)
        }
    }
}
