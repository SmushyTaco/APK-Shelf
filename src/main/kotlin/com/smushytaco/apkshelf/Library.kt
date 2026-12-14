@file:Suppress("kotlin:S1192", "SqlNoDataSourceInspection")

package com.smushytaco.apkshelf

import com.reandroid.apk.ApkModule
import com.reandroid.archive.ArchiveFile
import com.smushytaco.apkshelf.platform.DesktopPlatform
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.security.MessageDigest
import java.sql.DriverManager
import java.time.Instant
import java.util.*
import kotlin.io.path.*

private val packageId = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*")

@kotlinx.serialization.Serializable
data class ManifestInfo(@kotlinx.serialization.SerialName("package") val pkg: String, val code: Long, val version: String, val title: String,
                        val split: String?, val permissions: List<String>, val minSdk: Int?, val targetSdk: Int?)

// ARSCLib 1.4 shares a charset decoder between readers.
@Synchronized
internal fun readLauncherIcon(library: Library, release: Release) =
    LauncherIcon(library.files(release).filter { it.extension == "apk" }).read()

@Synchronized
fun inspectApk(path: Path): ManifestInfo = ApkModule.loadApkFile(path.toFile()).use { apk ->
    val xml = requireNotNull(apk.androidManifest) { tr("library.missingAndroidManifestIn", path.name) }
    val pkg = requireNotNull(xml.packageName)
    require(pkg.matches(packageId)) { tr("library.invalidPackageName") }
    val high = xml.manifestElement.searchAttributeByName("versionCodeMajor")?.data ?: 0
    val low = requireNotNull(xml.versionCode) { tr("library.missingVersionCodeIn", path.name) }
    val label = xml.applicationLabelString ?: xml.applicationLabelReference?.let { id ->
        apk.tableBlock?.getResource(id)?.iterator()?.asSequence()?.firstNotNullOfOrNull { it.valueAsString }
    }
    ManifestInfo(pkg, (high.toLong() shl 32) or low.toUInt().toLong(), xml.versionName.orEmpty(),
        label?.takeIf { it.isNotBlank() } ?: pkg, xml.split?.takeIf(String::isNotBlank),
        xml.usesPermissions.orEmpty().toList(), xml.minSdkVersion, xml.targetSdkVersion)
}

@Synchronized
fun extractApk(
    source: Path, parent: Path, selected: Set<String> = emptySet(),
    onMissing: (String) -> Nothing = { throw java.nio.file.NoSuchFileException(it) }
): Path {
    val stage = Files.createTempDirectory(parent, ".extract-")
    try {
        source.readZip { root ->
            ArchiveFile(source.toFile()).use { archive ->
                // ZIP FS and ARSCLib's resource map normalize separators. Validate the original
                // central directory names and preserve their order for case collisions.
                val names = archive.files.asSequence().map { it.centralEntryHeader.fileName }
                    .filter { selected.isEmpty() || it in selected }.toList()
                if (selected.isNotEmpty()) (selected - names.toSet()).firstOrNull()?.let(onMissing)
                val paths = ExtractionPaths(stage, names)
                ApkModule(archive.createZipEntryMap()).use { apk ->
                    for (name in names) {
                        val target = paths.target(name)
                        extractEntry(root.resolve(name), target, apk)
                    }
                }
                paths.writeRenames()
            }
        }
        val folder = "${source.nameWithoutExtension}-contents-${UUID.randomUUID().toString().take(8)}"
        return Files.move(stage, parent.resolve(folder))
    } finally { stage.toFile().deleteRecursively() }
}

private fun extractEntry(entry: Path, target: Path, apk: ApkModule) {
    entry.inputStream().buffered().use { input ->
        input.mark(4)
        val binaryXml = entry.name.endsWith(".xml", true) &&
            input.readNBytes(4).contentEquals(byteArrayOf(3, 0, 8, 0))
        input.reset()
        if (binaryXml) {
            val xml = apk.loadResXmlDocument(entry.zipName)
            val content = java.io.StringWriter()
            val serializer = com.reandroid.xml.XMLFactory.newSerializer(content)
            xml.serialize(serializer, xml.packageBlock != null)
            serializer.flush()
            target.writeText(content.toString(), options = arrayOf(CREATE_NEW))
        } else Files.copy(input, target)
    }
}

private val renameFormat = Json { prettyPrint = true }
private val reservedNames = setOf("CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$") +
    (1..9).flatMap { listOf("COM$it", "LPT$it") }

// ZIP paths are case-sensitive. Let the destination filesystem decide which names actually collide.
private class ExtractionPaths(private val root: Path, names: List<String>) {
    private val originals = names.toCollection(sortedSetOf(String.CASE_INSENSITIVE_ORDER))
    private val directories = mutableMapOf<Pair<Path, String>, Path>()
    private val renamed = linkedMapOf<String, String>()

    fun target(name: String): Path {
        val segments = name.split('/')
        require(segments.none { it.isEmpty() || it == "." || it == ".." || '\\' in it || ':' in it ||
            it.endsWith('.') || it.endsWith(' ') || it.substringBefore('.').uppercase() in reservedNames }) {
            tr("library.cannotExtractUnsafeArchivePath", name)
        }
        var parent = root
        for (segment in segments.dropLast(1)) {
            parent = directories.getOrPut(parent to segment) {
                Files.createDirectory(available(parent, segment))
            }
        }
        val target = available(parent, segments.last())
        require(target.normalize().startsWith(root))
        val relative = target.relativeTo(root).invariantSeparatorsPathString
        if (relative != name) renamed[name] = relative
        return target
    }

    private fun available(parent: Path, name: String): Path {
        val original = parent.resolve(name)
        if (!original.exists()) return original
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val stem = name.take(dot)
        val extension = name.drop(dot)
        var n = 2
        while (true) {
            val suffix = " (${n++})"
            // POSIX component limits are in bytes. Never cut an emoji's surrogate pair.
            fun length(s: String) = if (DesktopPlatform.current == DesktopPlatform.WINDOWS) s.length
                else s.encodeToByteArray().size
            val tail = suffix + extension
            var prefix = stem
            require(length(tail) <= 255) { tr("library.cannotExtractUnsafeArchivePath", name) }
            while (length(prefix) + length(tail) > 255) {
                prefix = prefix.substring(0, prefix.offsetByCodePoints(prefix.length, -1))
            }
            val candidate = parent.resolve(prefix + tail)
            if (!candidate.exists() && candidate.relativeTo(root).invariantSeparatorsPathString !in originals) return candidate
        }
    }

    fun writeRenames() {
        if (renamed.isEmpty()) return
        val report = available(root, "apk-shelf-renames.json")
        report.writeText(renameFormat.encodeToString(renamed), options = arrayOf(CREATE_NEW))
    }
}

fun digest(path: Path, algorithm: String = "SHA-256"): String {
    val hash = MessageDigest.getInstance(algorithm)
    path.inputStream().buffered().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            hash.update(buffer, 0, n)
        }
    }
    return HexFormat.of().formatHex(hash.digest())
}

data class Release(val id: String, val pkg: String, val code: Long, val version: String,
                   val title: String, val size: Long, val added: Instant, val collection: String,
                   val components: List<String>, val targets: List<PlayTarget> = emptyList(),
                   val developer: String = "", val minSdk: Int? = null, val targetSdk: Int? = null,
                   val architectures: Set<String>? = null) {
    val hasSplits get() = components.any { it.startsWith("split_") && it.endsWith(".apk") }
    val hasExpansions get() = components.any { it.endsWith(".obb") }
    val hasMultipleFiles get() = hasSplits || hasExpansions

    init {
        require(UUID.fromString(id).toString() == id && pkg.matches(packageId)) { tr("library.invalidReleaseIdentifier") }
    }
    override fun toString() = "$title · ${version.ifBlank { code.toString() }}"
}

class Library(val root: Path = defaultRoot()) {
    private val objects = root.resolve("packages").createDirectories()
    private val db = root.resolve("shelf.sqlite")
    private fun connect() = DriverManager.getConnection("jdbc:sqlite:${db.toAbsolutePath()}").also {
        it.createStatement().use { sql ->
            sql.execute("PRAGMA busy_timeout=30000")
            sql.execute("PRAGMA foreign_keys=ON")
        }
    }

    init {
        connect().use { conn -> conn.createStatement().use {
            it.execute("""CREATE TABLE IF NOT EXISTS releases(
                id TEXT PRIMARY KEY, pkg TEXT NOT NULL, code INTEGER NOT NULL, version TEXT NOT NULL,
                title TEXT NOT NULL, size INTEGER NOT NULL, added INTEGER NOT NULL, collection TEXT NOT NULL DEFAULT '',
                fingerprint TEXT NOT NULL UNIQUE)""")
            it.execute("""CREATE TABLE IF NOT EXISTS play_targets(
                release_id TEXT NOT NULL REFERENCES releases(id) ON DELETE CASCADE,
                device_id TEXT NOT NULL, languages TEXT NOT NULL,
                PRIMARY KEY(release_id, device_id, languages))""")
            it.execute("""CREATE TABLE IF NOT EXISTS release_specs(
                release_id TEXT PRIMARY KEY REFERENCES releases(id) ON DELETE CASCADE,
                min_sdk INTEGER, target_sdk INTEGER, abis TEXT NOT NULL)""")
            it.execute("CREATE TABLE IF NOT EXISTS developers(pkg TEXT PRIMARY KEY, developer TEXT NOT NULL)")
        } }
    }

    fun all(): List<Release> = connect().use { conn ->
        conn.autoCommit = false
        val targets = mutableMapOf<String, MutableList<PlayTarget>>()
        conn.createStatement().use { it.executeQuery(
            "SELECT release_id, device_id, languages FROM play_targets ORDER BY device_id, languages"
        ).use { rows ->
            while (rows.next()) {
                targets.getOrPut(rows.getString(1)) { mutableListOf() }
                    .add(PlayTarget(rows.getString(2), parseLanguages(rows.getString(3))))
            }
        } }
        conn.createStatement().use { it.executeQuery("""SELECT r.*, d.developer, s.min_sdk, s.target_sdk, s.abis
            FROM releases r LEFT JOIN developers d ON d.pkg=r.pkg LEFT JOIN release_specs s ON s.release_id=r.id
            ORDER BY r.added DESC, r.title""").use { rows ->
            buildList { while (rows.next()) add(Release(rows.getString("id"), rows.getString("pkg"),
                rows.getLong("code"), rows.getString("version"), rows.getString("title"), rows.getLong("size"),
                Instant.ofEpochMilli(rows.getLong("added")), rows.getString("collection"),
                rows.getString("fingerprint").lines().map { line -> line.substringBeforeLast(' ') },
                targets[rows.getString("id")].orEmpty(), rows.getString("developer").orEmpty(),
                rows.getObject("min_sdk") as? Int, rows.getObject("target_sdk") as? Int,
                rows.getString("abis")?.split(',')?.filter(String::isNotEmpty)?.toSet())) }
        } }
    }

    fun files(release: Release): List<Path> = objects.resolve(release.id).listDirectoryEntries().sortedBy { it.name }
    fun base(release: Release): Path = objects.resolve(release.id).resolve("base.apk")

    fun importFiles(paths: List<Path>, expected: Pair<String, Long>? = null, target: PlayTarget? = null,
                    developer: String = ""): List<Release> {
        require(target == null || expected != null) { tr("library.aPlayDownloadRequiresA") }
        val inputs = paths.flatMap { path ->
            if (path.isDirectory()) Files.walk(path).use { stream ->
                // Only open a generic ZIP when it was selected explicitly.
                stream.filter { it.isRegularFile() && supported(it) && !it.extension.equals("zip", true) }.toList()
            }
            else listOf(path)
        }.distinct()
        require(inputs.isNotEmpty() && inputs.all(::supported)) { tr("library.chooseApkApkmApksXapk") }
        val [archives, loose] = inputs.partition { it.extension.lowercase() in archiveExtensions }
        if (archives.isEmpty()) return validateParts(loose, expected).map { (manifest, parts) -> store(manifest, parts, target, developer) }
        require(expected == null) { tr("library.expectedIndividualPlayDeliveryFiles") }
        val staging = Files.createTempDirectory(root, ".import-")
        try {
            val validated = archives.mapIndexed { index, archive ->
                val parts = readArchive(archive, staging.resolve(index.toString()).createDirectory())
                validateParts(parts, null).singleOrNull()
                    ?: error(tr("library.chooseASingleDeviceVariant", archive.name))
            }
            val additional = if (loose.isEmpty()) emptyList() else validateParts(loose, null)
            return (validated + additional).map { (manifest, parts) -> store(manifest, parts) }.distinctBy { it.id }
        } finally {
            staging.toFile().deleteRecursively()
        }
    }

    private data class ImportSet(val manifest: ManifestInfo, val parts: List<Pair<Path, String>>)

    private fun validateParts(inputs: List<Path>, expected: Pair<String, Long>?): List<ImportSet> {
        val groups = inputs.filter { it.extension.equals("apk", true) }.map { it to inspectApk(it) }
            .groupBy { [_, m] -> m.pkg to m.code }
        require(groups.isNotEmpty()) { tr("library.aBaseApkIsRequired") }
        if (expected != null) require(groups.keys == setOf(expected)) { tr("library.deliveredApkIdentityDiffersFrom") }
        val expansions = inputs.filter { it.extension.equals("obb", true) }.groupBy { path ->
            val match = requireNotNull(Regex("(?:main|patch)\\.([0-9]+)\\.(.+)\\.obb").matchEntire(normalizeExpansion(path.name))) {
                tr("library.unrecognizedExpansionFilename", path.name)
            }
            val pkg = match.groupValues[2]
            val keys = groups.keys.filter { it.first == pkg }
            keys.singleOrNull() ?: keys.singleOrNull { it.second == match.groupValues[1].toLong() }
                ?: error(tr("library.chooseTheMatchingApkRelease", path.name))
        }
        return groups.map { [key, members] ->
            val manifest = members.singleOrNull { it.second.split == null }?.second
                ?: error(tr("library.chooseOneBaseApkFor", key.first))
            val parts = members.map { [path, info] ->
                val split = info.split
                require(split == null || split.matches(Regex("[A-Za-z0-9_.-]+"))) { tr("library.invalidSplitName") }
                path to (split?.let { "split_$it.apk" } ?: "base.apk")
            } + expansions[key].orEmpty().map { it to normalizeExpansion(it.name) }
            require(parts.map { it.second.lowercase() }.distinct().size == parts.size) { tr("library.duplicatePackageComponent") }
            ImportSet(manifest, parts)
        }
    }

    private fun store(m: ManifestInfo, parts: List<Pair<Path, String>>, target: PlayTarget? = null,
                      developer: String = ""): Release {
        val id = UUID.randomUUID().toString()
        val dir = objects.resolve(id).createDirectory()
        var retained = false
        try {
            val identity = parts.sortedBy { it.second }.joinToString("\n") { [source, name] ->
                val copy = Files.copy(source, dir.resolve(name))
                "$name ${digest(copy)}"
            }
            // Recheck every APK in case a selected file changed during the copy.
            for ([_, name] in parts) {
                if (!name.endsWith(".apk")) continue
                val staged = inspectApk(dir.resolve(name))
                val matches = if (name == "base.apk") staged == m else
                    staged.pkg == m.pkg && staged.code == m.code && "split_${staged.split}.apk" == name
                require(matches) { tr("library.theSelectedApkChangedDuring") }
            }
            val bytes = dir.listDirectoryEntries().sumOf { it.fileSize() }
            val abis = nativeArchitectures(dir.listDirectoryEntries("*.apk"))
            val added = Instant.now()
            val storedId = connect().use { conn ->
                conn.autoCommit = false
                conn.prepareStatement("""INSERT INTO releases
                    (id,pkg,code,version,title,size,added,fingerprint) VALUES (?,?,?,?,?,?,?,?)
                    ON CONFLICT(fingerprint) DO NOTHING""").use { s ->
                    listOf(id,m.pkg,m.code,m.version,m.title,bytes,added.toEpochMilli(),identity)
                        .forEachIndexed { i, value -> s.setObject(i + 1, value) }
                    s.executeUpdate()
                }
                val result = conn.prepareStatement("SELECT id FROM releases WHERE fingerprint=?").use { s ->
                    s.setString(1,identity)
                    s.executeQuery().use { check(it.next()); it.getString(1) }
                }
                // Identical deliveries share their files but retain every requested device/language combination.
                if (target != null) conn.prepareStatement(
                    "INSERT INTO play_targets(release_id,device_id,languages) VALUES(?,?,?) ON CONFLICT DO NOTHING"
                ).use { s ->
                    s.setString(1, result)
                    s.setString(2, target.deviceId)
                    s.setString(3, target.tags)
                    s.executeUpdate()
                }
                saveSpecs(conn, result, m, abis)
                if (developer.isNotBlank()) saveDeveloper(conn, m.pkg, developer)
                conn.commit()
                result
            }
            retained = storedId == id
            return all().first { it.id == storedId }
        } finally {
            if (!retained) dir.toFile().deleteRecursively()
        }
    }

    private fun saveSpecs(conn: java.sql.Connection, id: String, info: ManifestInfo, abis: Set<String>) {
        conn.prepareStatement("INSERT OR REPLACE INTO release_specs VALUES(?,?,?,?)").use {
            it.setString(1, id)
            it.setObject(2, info.minSdk)
            it.setObject(3, info.targetSdk)
            it.setString(4, abis.joinToString(","))
            it.executeUpdate()
        }
    }

    private fun saveDeveloper(conn: java.sql.Connection, pkg: String, name: String) {
        conn.prepareStatement("INSERT OR REPLACE INTO developers VALUES(?,?)").use {
            it.setString(1, pkg)
            it.setString(2, name)
            it.executeUpdate()
        }
    }

    internal fun recordDevelopers(names: Map<String, String>) = connect().use { conn ->
        conn.autoCommit = false
        names.forEach { [pkg, name] -> if (name.isNotBlank()) saveDeveloper(conn, pkg, name) }
        conn.commit()
    }

    // Older shelves are indexed once, on demand, without blocking startup.
    internal suspend fun indexedReleases(): List<Release> {
        val missing = all().filter { it.architectures == null }
        if (missing.isNotEmpty()) connect().use { conn ->
            for (release in missing) {
                currentCoroutineContext().ensureActive()
                // A missing or damaged archive must not prevent filtering the rest of the shelf.
                val [info, abis] = try {
                    val paths = release.components.filter { it.endsWith(".apk") }.map { objects.resolve(release.id).resolve(it) }
                    inspectApk(base(release)) to nativeArchitectures(paths)
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    continue
                }
                saveSpecs(conn, release.id, info, abis)
            }
        }
        return all()
    }

    fun categorize(release: Release, name: String) {
        connect().use { conn -> conn.prepareStatement("UPDATE releases SET collection=? WHERE id=?").use {
            it.setString(1, name.trim()); it.setString(2, release.id); it.executeUpdate()
        } }
    }

    fun remove(release: Release) {
        val dir = objects.resolve(release.id)
        val pending = root.resolve(".removing-${release.id}")
        connect().use { conn ->
            conn.autoCommit = false
            val deleted = conn.prepareStatement("DELETE FROM releases WHERE id=?").use {
                it.setString(1, release.id)
                it.executeUpdate()
            }
            if (deleted == 0) return
            if (dir.exists()) Files.move(dir, pending)
            try {
                conn.commit()
            } catch (failure: Exception) {
                if (pending.exists()) Files.move(pending, dir)
                throw failure
            }
        }
        check(pending.toFile().deleteRecursively()) { tr("library.archivedFilesAreInUse", pending) }
    }

    fun export(release: Release, parent: Path): Path {
        val destination = release.exportDestination(parent, ExportFormat.FOLDER)
        val stage = Files.createTempDirectory(parent, ".apk-shelf-")
        try {
            files(release).forEach { Files.copy(it, stage.resolve(it.name)) }
            return Files.move(stage, destination)
        } finally { stage.toFile().deleteRecursively() }
    }

    companion object {
        fun defaultRoot(): Path = Settings.load().shelf ?: Settings.home
        private val archiveExtensions = setOf("apkm", "apks", "xapk", "zip")
        private val supportedExtensions = archiveExtensions + setOf("apk", "obb")
        fun supported(p: Path) = p.extension.lowercase() in supportedExtensions
    }
}
