@file:Suppress("kotlin:S117", "PropertyName")

package com.smushytaco.apkshelf

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

@Serializable private data class SplitFile(val id: String, val file: String)
@Serializable private data class Expansion(val file: String, val install_location: String, val install_path: String)
@Serializable private data class XapkManifest(
    val xapk_version: Int, val package_name: String, val name: String, val version_code: String, val version_name: String,
    val min_sdk_version: String?, val target_sdk_version: String?, val total_size: Long, val permissions: List<String>,
    val split_configs: List<String>, val split_apks: List<SplitFile>, val expansions: List<Expansion>?
)

private data class ApkPart(val source: Path, val id: String, val entry: String)

fun Library.exportXapk(release: Release, parent: Path) = export(release, parent, ExportFormat.XAPK)

fun Library.export(release: Release, parent: Path, format: ExportFormat): Path {
    if (format == ExportFormat.FOLDER) return export(release, parent)
    require(format.supports(release)) {
        tr("xapk.thisReleaseIsAStandalone")
    }
    val components = files(release)
    require(components.map { it.name } == release.components) { tr("xapk.theArchivedComponentsHaveChanged") }
    val base = base(release)
    val info = inspectApk(base)
    require(info.pkg == release.pkg && info.code == release.code && info.split == null) {
        tr("xapk.theArchivedBaseApkDoes")
    }
    val parts = mutableListOf(ApkPart(base, "base", "${info.pkg}.apk"))
    val expansions = mutableListOf<Path>()
    for (file in components) {
        if (file == base) continue
        when (file.extension) {
            "apk" -> {
                (val pkg, val code, val split1 = split) = inspectApk(file)
                val id = requireNotNull(split1) { tr("xapk.expectedASplitApkIn", file.name) }
                require(
                    pkg == info.pkg && code == info.code && id != "base" &&
                    id.matches(Regex("[A-Za-z0-9_.-]+")) && file.name == "split_$id.apk") {
                    tr("xapk.mismatchedSplit", file.name)
                }
                val name = if (id.equals(info.pkg, ignoreCase = true)) file.name else "$id.apk"
                parts.add(ApkPart(file, id, name))
            }
            "obb" -> {
                require(file.name.endsWith(".${info.pkg}.obb")) { tr("xapk.mismatchedExpansion", file.name) }
                expansions.add(file)
            }
            else -> error(tr("xapk.unexpectedFileInRelease", file.name))
        }
    }
    require(components.sumOf { it.fileSize() } == release.size) { tr("xapk.theArchivedReleaseIsIncomplete") }

    fun obbPath(file: Path) = "Android/obb/${info.pkg}/${file.name}"
    fun xapkManifest() = archiveJson.encodeToJsonElement(XapkManifest(
        2, info.pkg, info.title, info.code.toString(), info.version, info.minSdk?.toString(), info.targetSdk?.toString(),
        release.size, info.permissions, parts.drop(1).map { it.id }, parts.map { (val id, val entry) ->
            SplitFile(
                id,
                entry
            ) },
        expansions.map { Expansion(obbPath(it), "EXTERNAL_STORAGE", obbPath(it)) }.ifEmpty { null }
    )).jsonObject
    val metadata = when (format) {
        ExportFormat.ZIP -> emptyMap()
        ExportFormat.XAPK -> mapOf("manifest.json" to xapkManifest())
        ExportFormat.APKS -> saiMetadata(info, release.hasSplits, parts.sumOf { it.source.fileSize() })
        ExportFormat.APKM -> mapOf("info.json" to apkmMetadata(info, parts.drop(1).map { it.id }, expansions))
        ExportFormat.FOLDER -> error(tr("xapk.folderExportsUseIndividualFiles"))
    }
    val destination = release.exportDestination(parent, format)
    val staging = Files.createTempFile(parent, ".apk-shelf-", ".part")
    try {
        if (format == ExportFormat.XAPK) {
            val entries = parts.associate { (val source, val entry) -> source to entry } + expansions.associateWith(::obbPath)
            writeReleaseZip(staging.outputStream(), entries.keys.toList(), metadata, entries::getValue)
        } else {
            writeReleaseZip(staging.outputStream(), components, metadata)
        }
        return Files.move(staging, destination)
    } finally { staging.deleteIfExists() }
}
