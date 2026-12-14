package com.smushytaco.apkshelf.cli

import com.smushytaco.apkshelf.*
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.nio.file.Path
import java.util.*
import kotlin.io.path.createDirectories
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.io.path.walk

@Serializable internal data class TargetResult(val device: String, val name: String, val languages: List<String>)
@Serializable internal data class ReleaseResult(
    val id: String, @SerialName("package") val pkg: String, val code: Long, val title: String, val collection: String,
    val targets: List<TargetResult>, val version: String, val developer: String, val bytes: Long, val added: String,
    val minSdk: Int?, val targetSdk: Int?, val architectures: Set<String>?, val splits: Boolean, val expansions: Boolean,
    val update: String? = null, val folder: String? = null, val sha256: String? = null,
    val permissions: List<String>? = null, val files: List<FileResult>? = null
) : ResultRow

internal fun PlayTarget.fields() = TargetResult(deviceId, deviceName, languages.map { it.toLanguageTag() })
internal fun Release.fields() = ReleaseResult(id, pkg, code, title,
    collection, targets.map { it.fields() }, version, developer, size, added.toString(), minSdk, targetSdk,
    architectures, hasSplits, hasExpansions)

private fun ManifestInfo.fields() = ManifestResult(pkg, code, version, title, split, permissions, minSdk, targetSdk)

private fun Invocation.destination(value: String) = when (value) {
    "default" -> settings.exports ?: exportDirectory()?.toPath() ?: invalid("DIR")
    "" -> invalid("DIR")
    else -> Path.of(value)
}

private suspend fun Invocation.listShelf() {
    fun sdk(key: String) = if (a[key] == "unknown") -1 else a.number(key)
    val type = Installation.entries.find { it.name.equals(a["type"] ?: "any", true) } ?: invalid("--type")
    val updates = UpdateState.entries.find { it.name.equals(a["updates"] ?: "any", true) } ?: invalid("--updates")
    val filters = ShelfFilters(a["developer"], a["arch"]?.let { if (it == "none") "" else it },
        sdk("min-sdk"), sdk("target-sdk"), type, updates)
    val device = a["device"]?.let { if (it == "unknown") "" else it }
    val check = if (updates == UpdateState.ANY) null else {
        val store = play()
        val cached = shell?.lastCheck?.takeUnless { a.has("refresh") }
        cached ?: LastCheck(store, checkUpdates(store, library.all())).also { shell?.lastCheck = it }
    }
    for (release in library.indexedReleases()) {
        if (!filters.accepts(release, check, device, a["collection"], query)) continue
        val fields = release.fields()
        output.row(if (check == null) fields else fields.copy(update = check.state(release, device).name.lowercase(Locale.ROOT)))
    }
}

internal suspend fun Invocation.shelf() {
    when (a.name) {
        "list" -> listShelf()
        "stats" -> library.all().let { rows ->
            output.row(StatsResult(rows.distinctBy { it.pkg }.size, rows.size,
                rows.sumOf { it.size }, rows.map { it.collection }.filter(String::isNotBlank).distinct()))
        }
        "versions" -> library.all().filter { it.pkg == words.single() }.sortedByDescending { it.code }
            .forEach { output.row(it.fields()) }
        "show" -> batch(words) { id ->
            val release = release(id)
            (val info, val files, val folder, val checksum) = library.releaseDetails(release)
            output.row(release.fields().copy(folder = folder, sha256 = checksum,
                minSdk = info.minSdk, targetSdk = info.targetSdk,
                permissions = info.permissions.filter { it.contains(a["permission"].orEmpty(), true) },
                files = files.map { (val name, val size) -> FileResult(name, size) }))
        }
        "import" -> library.importFiles(words.map { Path.of(it) }).forEach { output.row(it.fields()) }
        "inspect" -> batch(words) { output.row(inspectApk(Path.of(it)).fields()) }
        "contents", "extract" -> withContext(dispatchers.io) {
            val source = Path.of(words.first()).takeIf { it.isRegularFile() } ?: library.base(release(words.first()))
            if (a.name == "contents") {
                source.readZip { root ->
                    for (entry in root.walk()) {
                        val name = entry.zipName
                        if (name.contains(query, true)) output.row(FileResult(name, entry.fileSize()))
                    }
                }
            } else {
                val parent = destination(words[1]).createDirectories()
                val folder = extractApk(source, parent, words.drop(2).toSet(), ::missing)
                output.row(PathResult(folder.toString()))
            }
        }
        "export" -> {
            val formats = ExportFormat.entries.filter { a.has(it.name.lowercase(Locale.ROOT)) }
            if (formats.size > 1) invalid("--xapk | --apks | --apkm | --zip")
            val format = formats.singleOrNull() ?: ExportFormat.FOLDER
            val folder = destination(words.last())
            batch(words.dropLast(1)) { id ->
                val release = release(id)
                output.row(PathResult(library.export(release, folder.createDirectories(), format).toString(), id))
            }
        }
        "collection" -> batch(words.dropLast(1)) { id ->
            library.categorize(release(id), words.last())
            output.row(ShelfChange(id, words.last().trim()))
        }
        "remove" -> {
            confirm(tr("shelf.removeFromShelf"))
            batch(words) { id ->
                library.remove(release(id))
                output.row(ShelfChange(id))
            }
        }
        else -> invalid()
    }
}
