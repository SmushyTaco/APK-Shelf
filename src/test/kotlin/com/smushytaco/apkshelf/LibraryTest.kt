@file:Suppress("SqlNoDataSourceInspection")

package com.smushytaco.apkshelf

import com.aurora.gplayapi.model.App
import com.aurora.gplayapi.model.AppAssetPack
import com.aurora.gplayapi.model.AppFile
import com.aurora.gplayapi.model.Restriction
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock
import com.smushytaco.apkshelf.platform.DesktopPlatform
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.net.http.*
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.*
import javax.imageio.ImageIO
import kotlin.io.path.*

class LibraryTest {
    @TempDir lateinit var temp: Path
    private val pkg = "com.smushytaco.example"
    private fun apk(name: String = "one.apk", split: String? = null, version: Int = 17): Path {
        val manifest = AndroidManifestBlock().apply {
            packageName = pkg
            versionCode = version
            versionName = "1.7"
            getOrCreateApplicationElement()
            setApplicationLabel("Example")
            split?.let { setSplit(it, true) }
            manifestElement.getOrCreateElement("uses-permission").getOrCreateAndroidAttribute("name", 0x01010003)
                .setValueAsString("android.permission.INTERNET")
            refresh()
        }
        return temp.resolve(name).also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
                zip.write(manifest.bytes)
            }
        }
    }

    private fun withResources(vararg entries: Pair<String, String>): Path {
        val manifest = apk().readZip { it.resolve("AndroidManifest.xml").readBytes() }
        return temp.resolve("resources.apk").also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
                zip.write(manifest)
                for ([name, value] in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(value.toByteArray())
                }
            }
        }
    }

    @Test fun normalizesOnlyExpansionSuffixForLooseAndArchivedFiles() {
        val base = apk()
        val original = temp.resolve("main.17.$pkg.OBB").apply { writeText("payload") }
        val library = Library(temp.resolve("library"))
        val imported = library.importFiles(listOf(base, original)).single()
        assertEquals("payload", library.files(imported).single { it.name == "main.17.$pkg.obb" }.readText())
        assertEquals("payload", original.readText())
        val archive = temp.resolve("bundle.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("base.apk"))
            zip.write(base.readBytes())
            zip.putNextEntry(ZipEntry("Android/obb/$pkg/main.17.$pkg.ObB"))
            zip.write(original.readBytes())
        }
        assertEquals(imported.id, library.importFiles(listOf(archive)).single().id)
        assertEquals("patch.1.Some.App.obb", normalizeExpansion("patch.1.Some.App.OBB"))
        assertThrows(IllegalArgumentException::class.java) { normalizeExpansion("broken.OBB") }
    }

    @Test fun indexesNativeLibrariesOnImportAndWhenOpeningOlderShelves() = kotlinx.coroutines.runBlocking {
        val source = withResources("lib/x86_64/libtest.so" to "x", "assets/lib/dummy.so" to "ignore")
        val shelf = Library(temp.resolve("library"))
        (val id, val architectures) = shelf.importFiles(listOf(source)).single()
        assertEquals(setOf("x86_64"), architectures)
        val missing = shelf.importFiles(listOf(apk("missing.apk", version = 20))).single()
        shelf.base(missing).deleteExisting()
        java.sql.DriverManager.getConnection("jdbc:sqlite:${shelf.root.resolve("shelf.sqlite")}").use { db ->
            db.createStatement().use { it.executeUpdate("DELETE FROM release_specs") }
        }
        assertTrue(shelf.all().all { it.architectures == null })
        shelf.recordDevelopers(mapOf(pkg to "Test Studio"))
        (val developer, val architectures1 = architectures) = shelf.indexedReleases().single { it.id == id }
        assertEquals("Test Studio", developer)
        assertEquals(setOf("x86_64"), architectures1)
    }

    @Test fun extractKeepsCaseVariantsAndExistingNumberedNames() {
        val source = withResources("res/-X8.xml" to "first", "res/-x8.xml" to "second",
            "res/-x8 (2).xml" to "third", "res/0K7" to "fourth", "res/0k7" to "fifth")
        val dir = extractApk(source, temp)
        val report = dir.resolve("apk-shelf-renames.json")
        val insensitive = dir.resolve("RES/-X8.xml").exists()
        assertEquals(insensitive, report.exists())
        assertEquals("first", dir.resolve("res/-X8.xml").readText())
        assertEquals("second", dir.resolve(if (insensitive) "res/-x8 (3).xml" else "res/-x8.xml").readText())
        assertEquals("third", dir.resolve("res/-x8 (2).xml").readText())
        assertEquals("fourth", dir.resolve("res/0K7").readText())
        assertEquals("fifth", dir.resolve(if (insensitive) "res/0k7 (2)" else "res/0k7").readText())
        if (insensitive) assertEquals(mapOf("res/-x8.xml" to "res/-x8 (3).xml", "res/0k7" to "res/0k7 (2)"),
            Json.decodeFromString<Map<String, String>>(report.readText()))
        val single = extractApk(source, temp, setOf("res/-x8.xml"))
        assertEquals("second", single.resolve("res/-x8.xml").readText())
        assertFalse(single.resolve("apk-shelf-renames.json").exists())
        assertEquals(1, single.resolve("res").listDirectoryEntries().size)
    }

    @Test fun extractKeepsDistinctDirectoriesAndProtectsAnExistingReportName() {
        val source = withResources("assets/A/a" to "A", "assets/a/a" to "a", "assets/a/b" to "b",
            "apk-shelf-renames.json" to "original")
        val dir = extractApk(source, temp)
        assertEquals("original", dir.resolve("apk-shelf-renames.json").readText())
        assertEquals("A", dir.resolve("assets/A/a").readText())
        val insensitive = dir.resolve("ASSETS").exists()
        val other = dir.resolve(if (insensitive) "assets/a (2)" else "assets/a")
        assertEquals("a", other.resolve("a").readText())
        assertEquals("b", other.resolve("b").readText())
        assertEquals(insensitive, dir.resolve("apk-shelf-renames (2).json").exists())
    }

    @Test fun unsafeExtractionPathStillAbortsAndCleansUp() {
        val source = withResources("res/A" to "one", "res/a" to "two", "../outside" to "three")
        val destination = temp.resolve("output").createDirectory()
        assertThrows(IllegalArgumentException::class.java) { extractApk(source, destination) }
        assertFalse(destination.resolve("outside").exists())
        assertTrue(destination.listDirectoryEntries().isEmpty())
    }

    @Test fun extractionRejectsNamesThatZipFileSystemWouldNormalize() {
        val destination = temp.resolve("output").createDirectory()
        for (name in listOf("/absolute.txt", "assets//item.txt")) {
            val source = withResources(name to "content")
            assertThrows(IllegalArgumentException::class.java) { extractApk(source, destination) }
            assertTrue(destination.listDirectoryEntries().isEmpty())
        }
    }

    @Test fun importSurvivesReopenAndExportsEveryPart() {
        val lib = Library(temp.resolve("library"))
        val base = apk()
        val split = apk("en.apk", "config.en")
        val obb = temp.resolve("main.12.$pkg.obb").apply { writeText("expansion") }
        val release = lib.importFiles(listOf(base, split, obb), pkg to 17L).single()
        assertEquals("Example", release.title)
        assertEquals(listOf("android.permission.INTERNET"), inspectApk(lib.base(release)).permissions)
        lib.categorize(release, "Tools")
        val reopened = Library(lib.root)
        assertEquals("Tools", reopened.all().single().collection)
        val decoded = extractApk(reopened.base(release), temp)
        assertTrue(decoded.resolve("AndroidManifest.xml").readText().contains(pkg))
        val dest = reopened.export(release, temp)
        assertArrayEquals(base.readBytes(), dest.resolve("base.apk").readBytes())
        assertArrayEquals(split.readBytes(), dest.resolve("split_config.en.apk").readBytes())
        assertEquals("expansion", dest.resolve(obb.name).readText())
        assertThrows(Exception::class.java) { reopened.export(release, temp) }
        reopened.remove(release)
        assertTrue(lib.all().isEmpty())
        assertTrue(base.exists())
    }

    @Test fun versionHistoryMatchesThePackageFiltersAndSortsDistinctCodes() {
        fun result(code: String, name: String, app: String = pkg, rank: String = "TRUSTED") =
            """{"package":"$app","file":{"vername":"$name","vercode":$code,"malware":{"rank":"$rank"}}}"""
        val entries = listOf(
            result("8", "1.2.0"), result("10", "1.4.0"), result("10", "duplicate"),
            result("11", "other", "com.example.other"), result("999", "unknown", rank = "UNKNOWN"),
            result("-4", "invalid"), result("2100000001", "too big"), "{}", "null"
        )
        val json = """{"info":{"status":"OK"},"list":[${entries.joinToString()}]}"""
        assertEquals(listOf(VersionHint(10, "1.4.0"), VersionHint(8, "1.2.0")), VersionHistory.parse(pkg, json))
        assertTrue(VersionHistory.parse("com.example.absent", json).isEmpty())
        assertThrows(IllegalStateException::class.java) {
            VersionHistory.parse(pkg, """{"info":{"status":"FAIL"},"list":[]}""")
        }
    }

    @Test fun updatesCompareAllCollectionsAndIncludePlayAssetOffers() {
        val library = Library(temp.resolve("library"))
        val archived = library.importFiles(listOf(apk())).single()
        val latest = latestReleases(listOf(archived, archived.copy(code = 14, collection = "Earlier")))
        val update = App(packageName = pkg, versionCode = 18, assetPacks = listOf(AppAssetPack(name = "maps")))
        val offers = listOf(update.copy(versionCode = 17), update.copy(versionCode = 15),
            update.copy(restriction = Restriction.GENERIC), update.copy(packageName = "other.app"), update)
        assertSame(update, availableUpdates(latest, offers).single())
    }

    @Test fun sameFilesKeepAllTargetsAndDifferentSplitsKeepSeparateReleases() {
        val lib = Library(temp.resolve("library"))
        val base = apk()
        val english = apk("en.apk", "config.en")
        val french = apk("fr.apk", "config.fr")
        val files = listOf(base, english)
        val phone = PlayTarget("px_9a", parseLanguages("en-US"))
        val tablet = PlayTarget("px_tablet", parseLanguages("en-US,fr-FR"))
        val unknown = lib.importFiles(files).single()
        assertTrue(unknown.matchesDevice(""))
        assertFalse(unknown.matchesDevice(phone.deviceId))
        lib.categorize(unknown, "Personal")
        val pool = Executors.newFixedThreadPool(2)
        try {
            val ids = pool.invokeAll(listOf(phone, tablet, phone).map { target ->
                Callable { lib.importFiles(files, pkg to 17L, target).single().id }
            }).map { it.get() }
            assertEquals(setOf(unknown.id), ids.toSet())
        } finally { pool.shutdownNow() }
        val shared = Library(lib.root).all().single()
        assertEquals(listOf(phone, tablet), shared.targets)
        assertEquals("Multiple devices (2)", deviceSummary(shared.targets))
        assertTrue(shared.matchesDevice(tablet.deviceId))
        assertFalse(shared.matchesDevice(""))
        assertEquals("Personal", shared.collection)
        assertEquals(1, lib.root.resolve("packages").listDirectoryEntries().size)
        (val id, val targets) = lib.importFiles(listOf(base, french), pkg to 17L, tablet).single()
        assertNotEquals(shared.id, id)
        assertEquals(listOf(tablet), targets)
        assertEquals(2, lib.all().size)
        lib.remove(shared)
        assertEquals(id, lib.all().single().id)
        java.sql.DriverManager.getConnection("jdbc:sqlite:${lib.root.resolve("shelf.sqlite")}").use { c ->
            c.createStatement().use { s ->
                s.executeQuery("SELECT count(*) FROM play_targets").use { rows ->
                    assertTrue(rows.next())
                    assertEquals(1, rows.getInt(1))
                }
            }
        }
    }

    @Test fun exportNamesKeepVariantsSeparateInEveryFormat() {
        val lib = Library(temp.resolve("library"))
        val base = apk()
        val phone = PlayTarget("px_9a", parseLanguages("en-US,fr-FR"))
        val tablet = PlayTarget("px_tablet", parseLanguages("en-US,es-ES"))
        val a = lib.importFiles(listOf(base, apk("phone.apk", "config.xxhdpi")), pkg to 17L, phone).single()
        val b = lib.importFiles(listOf(base, apk("tablet.apk", "config.xhdpi")), pkg to 17L, tablet).single()
        for (format in ExportFormat.entries) {
            val ext = if (format == ExportFormat.FOLDER) "" else ".${format.name.lowercase()}"
            val first = lib.export(a, temp, format)
            val second = lib.export(b, temp, format)
            assertEquals("$pkg-17-px_9a-en-US+fr-FR-${a.id.take(8)}$ext", first.name)
            assertEquals("$pkg-17-px_tablet-en-US+es-ES-${b.id.take(8)}$ext", second.name)
            val check = if (first.isDirectory()) first.resolve("base.apk") else first
            val before = digest(check)
            assertThrows(java.nio.file.FileAlreadyExistsException::class.java) { lib.export(a, temp, format) }
            assertEquals(before, digest(check))
        }
    }

    @Test fun exportNamesReflectSharedTargetsAndUnknownImports() {
        val lib = Library(temp.resolve("library"))
        val files = listOf(apk())
        val local = lib.importFiles(files).single()
        val suffix = local.id.take(8)
        assertEquals("$pkg-17-unknown-$suffix", lib.export(local, temp).name)
        val tablet = PlayTarget("px_tablet", parseLanguages("en-US"))
        val phone = tablet.copy(deviceId = "px_9a")
        val samsung = PlayTarget("sm_s25u", parseLanguages("de-DE,fr-FR"))
        val shared = listOf(samsung, tablet, phone, phone).map {
            lib.importFiles(files, pkg to 17L, it).single()
        }.last()
        val output = lib.export(shared, temp)
        assertEquals("$pkg-17-px_9a+px_tablet-en-US__sm_s25u-de-DE+fr-FR-$suffix", output.name)
        assertEquals(output, shared.copy(targets = shared.targets.reversed()).exportDestination(temp, ExportFormat.FOLDER))
        val unsafe = local.copy(targets = listOf(tablet.copy(deviceId = "../unsafe:device")))
        assertEquals("$pkg-17-unknown-en-US-$suffix.zip", unsafe.exportDestination(temp, ExportFormat.ZIP).name)
    }

    @Test fun longExportNamesKeepTheCodeIdAndExtensionAndReserveRoomForFolderContents() {
        val lib = Library(temp.resolve("library"))
        val release = lib.importFiles(listOf(apk())).single().copy(
            pkg = "com." + "long".repeat(48) + ".example",
            targets = playDevices.map { PlayTarget(it.id, parseLanguages("en-US,es-MX,ja-JP,zh-Hant-TW")) },
            components = listOf("base.apk", "split_config.arm64_v8a.apk")
        )
        // Only calculate paths here. Keep the two shortening cases independent of the host temp directory.
        val parent = temp.toAbsolutePath().root.resolve("exports")
        for (format in ExportFormat.entries) {
            val output = release.exportDestination(parent, format, DesktopPlatform.WINDOWS)
            val ext = if (format == ExportFormat.FOLDER) "" else ".${format.name.lowercase()}"
            val longest = if (format == ExportFormat.FOLDER) output.resolve(release.components.last()) else output
            assertTrue(longest.toAbsolutePath().toString().length <= 259)
            assertTrue(output.name.endsWith("-${release.id.take(8)}$ext"))
            assertTrue(output.name.contains("-17-"))
            assertTrue(output.name.contains("bravia_vu2+22more-en-US+3more"), output.name)
            assertEquals(parent, output.parent)
        }
        val deep = parent.resolve("x".repeat(200))
        assertEquals(release.exportDestination(parent, ExportFormat.XAPK, DesktopPlatform.LINUX).name,
            release.exportDestination(deep, ExportFormat.XAPK, DesktopPlatform.LINUX).name)
        val compact = release.exportDestination(deep, ExportFormat.XAPK, DesktopPlatform.WINDOWS)
        assertTrue(compact.name.endsWith("-17-23dev-4lang-${release.id.take(8)}.xapk"), compact.name)
        assertTrue(compact.toString().length <= 259)
        assertThrows(IllegalArgumentException::class.java) {
            release.exportDestination(parent.resolve("x".repeat(215)), ExportFormat.FOLDER, DesktopPlatform.WINDOWS)
        }
    }

    @Test fun legacyCatalogOpensWithoutAssigningTheCurrentDevice() {
        val root = temp.resolve("legacy")
        val old = Library(root).importFiles(listOf(apk())).single()
        java.sql.DriverManager.getConnection("jdbc:sqlite:${root.resolve("shelf.sqlite")}").use { c ->
            c.createStatement().use { it.execute("DROP TABLE play_targets") }
        }
        val reopened = Library(root).all().single()
        assertEquals(old, reopened)
        assertEquals("Unknown", reopened.targetSummary)
    }

    @Test fun variantUpdatesUseEachDevicesNewestBuildAndOriginalLanguages() = kotlinx.coroutines.runBlocking {
        val release = Library(temp.resolve("library")).importFiles(listOf(apk())).single()
        val store = PlayStore("px_9a", java.util.Locale.US)
        val tablet = PlayTarget("px_tablet", parseLanguages("de-DE,es-ES"))
        val bilingual = store.target.copy(languages = parseLanguages("en-US,fr-FR"))
        val older = release.copy(targets = listOf(store.target, tablet, bilingual))
        val latest = release.copy(code = 22L, targets = listOf(store.target))
        val seen = mutableSetOf<PlayTarget>()
        (val updates, val failures) = store.checkShelf(listOf(older, latest)) { client, names ->
            seen.add(client.target)
            assertEquals(listOf(pkg), names)
            listOf(App(packageName = pkg, versionCode = 20))
        }
        assertEquals(older.targets.toSet(), seen)
        assertEquals(setOf(tablet, bilingual), updates.map { it.store.target }.toSet())
        assertTrue(failures.isEmpty())
        assertEquals("px_9a", store.profile)
        (val updates1 = updates, val failures1 = failures) = store.checkShelf(listOf(older)) { client, _ ->
            if (client.target == tablet) error("offline")
            listOf(App(packageName = pkg, versionCode = 19))
        }
        assertEquals(2, updates1.size)
        assertTrue(failures1.single().contains("px_tablet"))
        assertEquals(setOf(store.target), updateGroups(listOf(release), store.target).keys)
    }

    @Test fun incompleteOrMismatchedDeliveryLeavesNoEntry() {
        val lib = Library(temp.resolve("library"))
        assertThrows(IllegalStateException::class.java) { lib.importFiles(listOf(apk("en.apk", "config.en"))) }
        val base = apk()
        assertThrows(IllegalArgumentException::class.java) { lib.importFiles(listOf(base), pkg to 18L) }
        assertTrue(lib.all().isEmpty())
        verifyDelivery(base, AppFile(name = "base.apk", size = base.fileSize(), sha256 = digest(base)))
        assertThrows(IllegalArgumentException::class.java) { verifyDelivery(base, AppFile(sha256 = "wrong")) }
    }

    @Test fun concurrentReimportsShareOneRelease() {
        val lib = Library(temp.resolve("library"))
        val base = apk()
        Executors.newFixedThreadPool(3).use { executor ->
            val ids = executor.invokeAll(List(3) { Callable { lib.importFiles(listOf(base)).single().id } })
                .map { it.get() }.toSet()
            assertEquals(1, ids.size)
        }
        assertEquals(1, lib.root.resolve("packages").listDirectoryEntries().size)
    }

    @Test fun shareQrPreservesQuietZoneAndFinderPattern() {
        val image = ImageIO.read(qrPng("https://example.org/example.apk").inputStream())
        assertEquals(image.width, image.height)
        assertEquals(0, image.width % QR_SCALE)
        val border = 4 * QR_SCALE
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val edge = minOf(x, y, image.width - 1 - x, image.height - 1 - y)
            if (edge < border) assertEquals(0xffffff, image.getRGB(x, y) and 0xffffff)
        }
        // The top-left finder is a black 7×7 square, a white ring and a black 3×3 center.
        for (y in 0 until 7 * QR_SCALE) for (x in 0 until 7 * QR_SCALE) {
            val ring = maxOf(kotlin.math.abs(x / QR_SCALE - 3), kotlin.math.abs(y / QR_SCALE - 3))
            assertEquals(if (ring == 2) 0xffffff else 0, image.getRGB(border + x, border + y) and 0xffffff)
        }
    }

    @Test fun shareServesOnlySelectedReleaseAndCloses() {
        val lib = Library(temp.resolve("library"))
        val base = apk()
        val release = lib.importFiles(listOf(base)).single()
        val client = HttpClient.newHttpClient()
        val url = Share.start(lib, release, InetAddress.getByName("127.0.0.1") as Inet4Address).use { share ->
            val request = HttpRequest.newBuilder(URI(share.url)).GET().build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofByteArray())
            assertEquals(200, response.statusCode())
            assertEquals("application/vnd.android.package-archive", response.headers().firstValue("Content-Type").orElseThrow())
            assertEquals("attachment; filename=\"${release.pkg}-${release.code}.apk\"",
                response.headers().firstValue("Content-Disposition").orElseThrow())
            assertArrayEquals(base.readBytes(), response.body())
            assertEquals(404, client.send(HttpRequest.newBuilder(URI(share.url + "/other")).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode())
            assertNotNull(ImageIO.read(qrPng(share.url).inputStream()))
            share.url
        }
        assertThrows(java.io.IOException::class.java) {
            client.send(HttpRequest.newBuilder(URI(url)).build(), HttpResponse.BodyHandlers.discarding())
        }
    }

    @Test fun savedProfileRequiresItsPasswordAndPreservesDevice() {
        val profiles = Profiles(temp)
        val session = com.aurora.gplayapi.session.AuthenticatedSession(
            email = "example@invalid.test", authToken = "test-session-secret", aasToken = "test-long-lived-secret",
            device = com.aurora.gplayapi.device.DeviceRegistry.default, locale = java.util.Locale.US,
            gsfId = "test-device", deviceConfigToken = "test-config", checkinConsistencyToken = "test-checkin"
        )
        profiles.save("Test phone", "example-passphrase".toCharArray(), session)
        assertEquals(listOf("Test phone"), profiles.names())
        val stored = temp.resolve("profiles/profile-Test phone.shelf").readBytes().decodeToString()
        assertFalse(stored.contains(session.authToken))
        assertThrows(IllegalArgumentException::class.java) { profiles.read("Test phone", "incorrect".toCharArray()) }
        (val email, val aasToken, val device) = profiles.read("Test phone", "example-passphrase".toCharArray())
        assertEquals(session.email, email)
        assertEquals(session.device.fingerprint, device.fingerprint)
        assertEquals(session.aasToken, aasToken)
        profiles.remove("Test phone")
        assertTrue(profiles.names().isEmpty())
    }

    @Test fun mixedBatchIsValidatedBeforeCatalogChanges() {
        val library = Library(temp.resolve("shelf"))
        val valid = apk()
        val incomplete = apk("other.apk", "config.arm64", version = 18)
        assertThrows(IllegalStateException::class.java) { library.importFiles(listOf(valid, incomplete)) }
        assertTrue(library.all().isEmpty())
    }

    @Test fun cliManagesAReleaseInTheChosenHome() {
        val shelf = temp.resolve("shelf")
        val cli = com.smushytaco.apkshelf.cli.Cli(temp)
        val input = apk()
        assertEquals(0, cli.execute(arrayOf("--home", shelf.toString(), "import", input.toString())))
        val library = Library(shelf)
        val release = library.all().single()
        assertEquals(0, cli.execute(arrayOf("--home", shelf.toString(), "collection", release.id, "Maps")))
        assertEquals("Maps", library.all().single().collection)
        assertEquals(2, cli.execute(arrayOf("--home", shelf.toString(), "remove", "--non-interactive", release.id)))
        assertEquals(1, library.all().size)
        assertEquals(0, cli.execute(arrayOf("--home", shelf.toString(), "remove", release.id, "--yes")))
        assertTrue(library.all().isEmpty())
        assertTrue(input.exists())
    }

    @Test fun cliFiltersShowsExtractsAndExportsInBatches() {
        val root = temp.resolve("cli")
        val library = Library(root)
        val first = library.importFiles(listOf(withResources("assets/item.txt" to "saved"), apk("split.apk", "config.en"))).single()
        val second = library.importFiles(listOf(apk("new.apk", version = 18))).single()
        fun run(vararg args: String, code: Int = 0): JsonArray {
            val data = java.io.ByteArrayOutputStream()
            val cli = com.smushytaco.apkshelf.cli.Cli(root, java.io.PrintStream(data))
            val actual = cli.execute(arrayOf("--json", *args))
            val json = Json.parseToJsonElement(data.toString(Charsets.UTF_8)).jsonObject
            assertEquals(code, actual, json.toString())
            return json.getValue("data").jsonArray
        }
        assertEquals(2, run("collection", first.id, second.id, "Books").size)
        val matches = run("list", "--collection", "Books", "--query", "EXAMPLE", "--arch", "none", "--type", "split")
        assertEquals(first.id, matches.single().jsonObject.getValue("id").jsonPrimitive.content)
        assertEquals(1, run("list", "--type", "single").size)
        assertEquals(2, run("versions", pkg).size)
        val ordered = run("versions", pkg, "--sort", "code")
        assertEquals(listOf(17, 18), ordered.map { it.jsonObject.getValue("code").jsonPrimitive.int })
        assertEquals(ordered.reversed(), run("versions", pkg, "--sort", "code", "--descending").toList())
        val copied = mutableListOf<String>()
        val cli = com.smushytaco.apkshelf.cli.Cli(root, clipboard = { copied.add(it) })
        assertEquals(0, cli.execute(arrayOf("show", first.id, "--copy", "package")))
        assertEquals(listOf(pkg), copied)
        assertTrue(run("show", first.id, "--permission", "internet").toString().contains("android.permission.INTERNET"))
        assertEquals(1, run("contents", first.id, "--query", "assets").size)
        val out = temp.resolve("files").toString()
        val dir = Path.of(run("extract", first.id, out, "assets/item.txt").single().jsonObject.getValue("path").jsonPrimitive.content)
        assertEquals("saved", dir.resolve("assets/item.txt").readText())
        assertFalse(dir.resolve("AndroidManifest.xml").exists())
        run("extract", first.id, out, "missing.txt", code = 3)
        run("extract", first.id, out, "assets//item.txt", code = 3)
        run("extract", first.id, out, "assets", code = 3)
        assertEquals(2, run("export", first.id, second.id, out).size)
        assertEquals(1, run("export", first.id, second.id, out, "--zip", code = 8).size)
        run("install", first.id, second.id, "serial", code = 2)
        run("remove", "--yes", first.id, second.id)
        assertTrue(library.all().isEmpty())
    }

    @Test fun cliPublishesShareWhileOpenAndClosesItOnTimeout() {
        val shelf = temp.resolve("share")
        val input = apk()
        val release = Library(shelf).importFiles(listOf(input)).single()
        val png = temp.resolve("share.png")
        val reader = java.io.PipedInputStream()
        val out = java.io.PrintStream(java.io.PipedOutputStream(reader), true)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val server = pool.submit(Callable {
                out.use {
                    com.smushytaco.apkshelf.cli.Cli(shelf, out).execute(arrayOf("--json", "share", release.id,
                        "--seconds", "2", "--qr", png.toString()))
                }
            })
            val status = Json.parseToJsonElement(reader.bufferedReader().readLine()).jsonObject
            val url = status.getValue("data").jsonArray.single().jsonObject.getValue("url").jsonPrimitive.content
            assertTrue(url.startsWith("http://127.0.0.1:"))
            val request = HttpRequest.newBuilder(URI(url)).build()
            HttpClient.newHttpClient().use { client ->
                val response = client.send(request, HttpResponse.BodyHandlers.ofByteArray())
                assertArrayEquals(input.readBytes(), response.body())
                assertTrue(png.isRegularFile())
                assertEquals(0, server.get(5, java.util.concurrent.TimeUnit.SECONDS))
                assertThrows(java.io.IOException::class.java) { client.send(request, HttpResponse.BodyHandlers.discarding()) }
            }
        } finally { reader.close(); pool.shutdownNow() }
    }

    @Test fun splitShareReturnsAllPartsInOneZip() {
        val library = Library(temp.resolve("shelf"))
        val release = library.importFiles(listOf(apk(), apk("en.apk", "config.en"))).single()
        Share.start(library, release, InetAddress.getByName("127.0.0.1") as Inet4Address).use { share ->
            val response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI(share.url)).build(),
                HttpResponse.BodyHandlers.ofInputStream())
            ZipInputStream(response.body()).use { zip ->
                assertEquals("application/zip", response.headers().firstValue("Content-Type").orElseThrow())
                assertEquals("attachment; filename=\"${release.pkg}-${release.code}.zip\"",
                    response.headers().firstValue("Content-Disposition").orElseThrow())
                val names = generateSequence { zip.nextEntry }.map { it.name }.toList()
                assertEquals(listOf("base.apk", "split_config.en.apk"), names)
            }
        }
    }

    @Test fun xapkIncludesOriginalApksAndExpansionWithMatchingManifest() {
        val library = Library(temp.resolve("library"))
        val base = apk()
        val split = apk("locale.apk", "config.en")
        val obb = temp.resolve("main.12.$pkg.obb").apply { writeText("expansion") }
        val release = library.importFiles(listOf(base, split, obb)).single()
        val archive = library.exportXapk(release, temp)
        archive.readZip { root ->
            fun read(name: String) = root.resolve(name).readBytes()
            val json = Json.parseToJsonElement(read("manifest.json").decodeToString()).jsonObject
            assertEquals(2, json.getValue("xapk_version").jsonPrimitive.int)
            assertEquals(pkg, json.getValue("package_name").jsonPrimitive.content)
            assertEquals(release.size, json.getValue("total_size").jsonPrimitive.long)
            val mapping = json.getValue("split_apks").jsonArray.associate {
                it.jsonObject.getValue("id").jsonPrimitive.content to it.jsonObject.getValue("file").jsonPrimitive.content
            }
            assertEquals(setOf("base", "config.en"), mapping.keys)
            assertArrayEquals(base.readBytes(), read(mapping.getValue("base")))
            assertArrayEquals(split.readBytes(), read(mapping.getValue("config.en")))
            val expansion = json.getValue("expansions").jsonArray.single().jsonObject
            assertEquals("Android/obb/$pkg/${obb.name}", expansion.getValue("install_path").jsonPrimitive.content)
            assertArrayEquals(obb.readBytes(), read(expansion.getValue("file").jsonPrimitive.content))
        }
        val original = digest(archive)
        assertThrows(java.nio.file.FileAlreadyExistsException::class.java) { library.exportXapk(release, temp) }
        assertEquals(original, digest(archive))
        assertTrue(temp.listDirectoryEntries("*.part").isEmpty())
    }

    @Test fun xapkRefusesAnIncompleteRelease() {
        val library = Library(temp.resolve("library"))
        val release = library.importFiles(listOf(apk(), apk("en.apk", "config.en"))).single()
        library.files(release).single { it.name.startsWith("split_") }.deleteExisting()
        assertThrows(IllegalArgumentException::class.java) { library.exportXapk(release, temp) }
        assertTrue(temp.listDirectoryEntries("*.xapk").isEmpty())
    }

    @Test fun formatsDependOnEachSelectedRelease() {
        val library = Library(temp.resolve("library"))
        val base = apk()
        val single = library.importFiles(listOf(base)).single()
        val split = library.importFiles(listOf(base, apk("fr.apk", "config.fr"))).single()
        val obb = temp.resolve("main.12.$pkg.obb").apply { writeText("assets") }
        val expanded = library.importFiles(listOf(base, obb)).single()
        fun options(vararg items: Release) = ExportFormat.entries.filter { it.supportsAll(items.toList()) }
        assertEquals(listOf(ExportFormat.FOLDER), options(single))
        assertEquals(ExportFormat.entries, options(split))
        assertEquals(ExportFormat.entries, options(expanded))
        assertEquals(options(single), options(split, single))
        assertEquals(options(expanded), options(split, expanded))
        for (format in ExportFormat.entries.filterNot { it == ExportFormat.FOLDER }) {
            assertThrows(IllegalArgumentException::class.java) { library.export(single, temp, format) }
        }
        val xapk = library.exportXapk(expanded, temp)
        assertEquals(expanded.id, library.importFiles(listOf(xapk)).single().id)
    }

    @Test fun apksAndApkmPreserveMainAndPatchWithOrWithoutSplits() {
        val library = Library(temp.resolve("library"))
        val base = apk()
        val split = apk("fr.apk", "config.fr")
        val main = temp.resolve("main.12.$pkg.obb").apply { writeBytes(byteArrayOf(0, -1, 10)) }
        val patch = temp.resolve("patch.17.$pkg.obb").apply { writeText("updated assets") }
        for (apks in listOf(listOf(base), listOf(base, split))) {
            val release = library.importFiles(apks + listOf(main, patch)).single()
            for (format in listOf(ExportFormat.APKS, ExportFormat.APKM)) {
                val archive = library.export(release, temp, format)
                archive.readZip { root ->
                    fun metadata(name: String) = Json.parseToJsonElement(root.resolve(name).readText()).jsonObject
                    for (obb in listOf(main, patch)) {
                        assertArrayEquals(obb.readBytes(), root.resolve(obb.name).readBytes())
                    }
                    if (format == ExportFormat.APKM) {
                        val names = metadata("info.json").getValue("obb_files").jsonArray
                        assertEquals(listOf(main.name, patch.name), names.map { it.jsonPrimitive.content })
                    } else {
                        val meta = metadata("meta.sai_v2.json")
                        assertEquals(JsonPrimitive(apks.size > 1), meta["split_apk"])
                        val component = meta.getValue("backup_components").jsonArray.single().jsonObject
                        assertEquals(JsonPrimitive("apk_files"), component["type"])
                        assertEquals(JsonPrimitive(apks.sumOf { it.fileSize() }), component["size"])
                    }
                }
                assertEquals(release.id, library.importFiles(listOf(archive)).single().id)
            }
        }
    }

    @Test fun plainZipContainsOnlyReleaseFilesAndRoundTripsWithExpansions() {
        val library = Library(temp.resolve("library"))
        val base = apk()
        val split = apk("fr.apk", "config.fr")
        val obb = temp.resolve("main.12.$pkg.obb").apply { writeText("assets") }
        val release = library.importFiles(listOf(base, split, obb)).single()
        val archive = library.export(release, temp, ExportFormat.ZIP)
        assertEquals("zip", archive.extension)
        ZipInputStream(archive.inputStream()).use { zip ->
            for (file in library.files(release)) {
                assertEquals(file.name, zip.nextEntry?.name)
                assertArrayEquals(file.readBytes(), zip.readBytes())
            }
            assertNull(zip.nextEntry)
        }
        assertEquals(release.id, library.importFiles(listOf(archive)).single().id)
        assertThrows(java.nio.file.FileAlreadyExistsException::class.java) {
            library.export(release, temp, ExportFormat.ZIP)
        }
        val single = library.importFiles(listOf(base)).single()
        assertThrows(IllegalArgumentException::class.java) { library.export(single, temp, ExportFormat.ZIP) }
    }

    @Test fun archiveImportsKeepVariantsSeparateAndPreserveOriginalBytes() {
        val library = Library(temp.resolve("library"))
        val base = apk()
        val split = apk("en.apk", "config.en")
        val release = library.importFiles(listOf(base, split)).single()
        val apks = library.export(release, temp, ExportFormat.APKS)
        apks.readZip { root ->
            val json = root.resolve("meta.sai_v2.json").readText()
            val meta = Json.parseToJsonElement(json).jsonObject
            assertEquals(pkg, meta.getValue("package").jsonPrimitive.content)
            assertTrue(meta.getValue("split_apk").jsonPrimitive.boolean)
            assertEquals(2, meta.getValue("meta_version").jsonPrimitive.int)
        }
        val apkm = temp.resolve("alternate.apkm")
        ZipOutputStream(apkm.outputStream()).use { zip ->
            for (file in listOf(base, apk("fr.apk", "config.fr"))) {
                zip.putNextEntry(ZipEntry(file.name))
                zip.write(file.readBytes())
            }
        }
        val target = Library(temp.resolve("fresh"))
        val imported = target.importFiles(listOf(apks, apkm))
        assertEquals(2, imported.size)
        assertEquals(listOf("base.apk", "split_config.en.apk"), imported.first().components)
        assertEquals(listOf("base.apk", "split_config.fr.apk"), imported.last().components)
        assertArrayEquals(split.readBytes(), target.files(imported.first()).last().readBytes())
        assertEquals(imported.first().id, target.importFiles(listOf(library.exportXapk(release, temp))).single().id)
    }

    @Test fun apkmPreservesApksAndDescribesTheExportedVariant() {
        val library = Library(temp.resolve("library"))
        val files = listOf(
            apk(), apk("abi.apk", "config.arm64_v8a"), apk("density.apk", "config.xxhdpi"),
            apk("language.apk", "config.en"), apk("module.apk", "feature")
        )
        val release = library.importFiles(files).single()
        val archive = library.export(release, temp, ExportFormat.APKM)
        assertEquals("apkm", archive.extension)
        archive.readZip { root ->
            val entries = root.walk().map { it.zipName }.toSet()
            assertEquals(release.components.toSet() + "info.json", entries)
            val metadata = root.resolve("info.json").readText()
            val info = Json.parseToJsonElement(metadata).jsonObject
            assertEquals(JsonPrimitive(5), info["apkm_version"])
            assertFalse("obb_files" in info)
            assertEquals(JsonPrimitive(pkg), info["pname"])
            assertEquals(JsonPrimitive("17"), info["versioncode"])
            assertEquals(JsonPrimitive("1.7"), info["release_version"])
            assertEquals(JsonPrimitive("Example"), info["app_name"])
            assertEquals(JsonPrimitive("1"), info["min_api"])
            assertEquals(JsonPrimitive("arm64-v8a"), info.getValue("arches").jsonArray.single())
            assertEquals(JsonPrimitive("xxhdpi"), info.getValue("dpis").jsonArray.single())
            assertEquals(JsonPrimitive("en"), info.getValue("languages").jsonArray.single())
            for (file in library.files(release)) {
                val data = root.resolve(file.name).readBytes()
                assertArrayEquals(file.readBytes(), data)
            }
        }
        (val size, val components) = Library(temp.resolve("restored")).importFiles(listOf(archive)).single()
        assertEquals(release.components, components)
        assertEquals(release.size, size)
    }

    @Test fun importDetectsCorruptStoredEntryAndReleasesArchive() {
        val archive = temp.resolve("bundle.xapk")
        val bytes = apk().readBytes()
        val buffer = java.io.ByteArrayOutputStream()
        val offset: Int
        ZipOutputStream(buffer).use { zip ->
            zip.putNextEntry(ZipEntry("base.apk").apply {
                method = ZipEntry.STORED
                size = bytes.size.toLong()
                crc = CRC32().apply { update(bytes) }.value
            })
            offset = buffer.size()
            zip.write(bytes)
        }
        // Change one payload byte without updating the checksum in the directory.
        val data = buffer.toByteArray()
        data[offset] = (data[offset].toInt() xor 1).toByte()
        archive.writeBytes(data)
        val staging = temp.resolve("staging").createDirectory()
        val error = assertThrows(IllegalArgumentException::class.java) { readArchive(archive, staging) }
        assertEquals(tr("archives.damagedPackageIn", archive.name), error.message)
        archive.deleteExisting()
    }

    @Test fun invalidArchiveDoesNotLeaveAnyImportedFiles() {
        val library = Library(temp.resolve("library"))
        val bad = temp.resolve("corrupt.apkm").apply { writeText("bad zip") }
        assertThrows(IllegalArgumentException::class.java) { library.importFiles(listOf(apk(), bad)) }
        assertTrue(library.all().isEmpty())
        assertTrue(library.root.listDirectoryEntries(".import-*").isEmpty())
    }

    @Test fun desktopCanLoadAuroraDeviceResources() {
        assertTrue(PlayStore().profile.isNotBlank())
    }
}
