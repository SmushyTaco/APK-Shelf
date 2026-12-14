@file:Suppress("kotlin:S117", "PropertyName")

package com.smushytaco.apkshelf

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import java.io.OutputStream
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.ProviderNotFoundException
import java.util.zip.*
import kotlin.io.path.*

private val expansionName = Regex("(?:main|patch)\\.[0-9]+\\.[A-Za-z0-9_.]+\\.obb")

internal fun normalizeExpansion(name: String): String {
    val normalized = name.substringBeforeLast('.') + ".obb"
    require(name.endsWith(".obb", true) && expansionName.matches(normalized)) { tr("archives.invalidExpansionFilename", name) }
    return normalized
}

// Each reader owns its mount. Consume paths and streams before leaving the block.
internal inline fun <T> Path.readZip(block: (Path) -> T): T = try {
    FileSystems.newFileSystem(this).use { block(it.getPath("/")) }
} catch (e: ProviderNotFoundException) {
    // The ZIP provider may decline malformed archives with extensions such as .apks.
    throw IllegalArgumentException(tr("archives.selectAnUnencryptedZipBased", name), e)
} catch (e: ZipException) {
    throw IllegalArgumentException(tr("archives.selectAnUnencryptedZipBased", name), e)
}

internal val Path.zipName: String get() = toString().removePrefix("/")

// Archive metadata is optional. The Android manifests determine the package, version and split IDs.
internal fun readArchive(source: Path, staging: Path): List<Path> = source.readZip { root ->
    require(!root.resolve("toc.pb").exists()) {
        tr("archives.thisIsABundletoolApk")
    }
    val parts = root.walk().filter {
        it.name.endsWith(".apk", true) || it.name.endsWith(".obb", true)
    }.sortedBy { it.zipName }.toList()
    require(parts.isNotEmpty()) { tr("archives.noApksFoundIn", source.name) }
    val free = Files.getFileStore(staging).usableSpace
    var total = 0L
    parts.mapIndexed { index, entry ->
        val size = entry.fileSize()
        val crc = Files.getAttribute(entry, "zip:crc") as Long
        require(size in 0..(free / 2 - total)) { tr("archives.insufficientSpaceToImport", source.name) }
        total += size
        // Only use generated names or a validated OBB basename inside the staging directory.
        val name = if (entry.name.endsWith(".apk", true)) "$index.apk" else normalizeExpansion(entry.name)
        val file = staging.resolve(name)
        CheckedInputStream(entry.inputStream(), CRC32()).use { input ->
            file.outputStream(java.nio.file.StandardOpenOption.CREATE_NEW).buffered().use { output ->
                val buffer = ByteArray(65536)
                var written = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    written += count
                    require(written <= size) { tr("archives.incorrectEntrySizeIn", source.name) }
                    output.write(buffer, 0, count)
                }
                require(written == size && input.checksum.value == crc) {
                    tr("archives.damagedPackageIn", source.name)
                }
            }
        }
        file
    }
}

internal fun writeReleaseZip(
    output: OutputStream,
    components: List<Path>,
    metadata: Map<String, JsonObject> = emptyMap(),
    entryName: (Path) -> String = { it.name }
) {
    ZipOutputStream(output.buffered()).use { zip ->
        for ([name, json] in metadata) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(json.toString().encodeToByteArray())
            zip.closeEntry()
        }
        // APKs are already compressed. Stream them without buffering the whole release.
        zip.setLevel(Deflater.NO_COMPRESSION)
        for (component in components) {
            zip.putNextEntry(ZipEntry(entryName(component)))
            Files.copy(component, zip)
            zip.closeEntry()
        }
    }
}

enum class ExportFormat {
    FOLDER, XAPK, APKS, APKM, ZIP;
    val title get() = if (this == FOLDER) tr("exports.folder") else name

    fun supports(release: Release) = this == FOLDER || release.hasMultipleFiles

    fun supportsAll(selected: List<Release>) = selected.isNotEmpty() && selected.all(::supports)
}

internal val archiveJson = Json { explicitNulls = false }

@Serializable private data class ApkmInfo(
    val apkm_version: Int, val pname: String, val app_name: String, val apk_title: String, val release_title: String,
    val release_version: String, val versioncode: String, val min_api: String, val obb_files: List<String>?,
    val arches: List<String>, val dpis: List<String>, val languages: List<String>
)
@Serializable private data class BackupComponent(val type: String, val size: Long)
@Serializable private data class SaiInfo(
    @SerialName("package") val pkg: String, val label: String, val version_code: Long,
    val version_name: String, val export_timestamp: Long, val meta_version: Int? = null,
    val split_apk: Boolean? = null, val min_sdk: Int? = null, val target_sdk: Int? = null,
    val backup_components: List<BackupComponent>? = null
)

// APKM v5 stores identifiers as strings and describes the configurations present in this export.
internal fun apkmMetadata(info: ManifestInfo, splitIds: List<String>, expansions: List<Path>): JsonObject {
    val architectures = mapOf(
        "arm64_v8a" to "arm64-v8a", "armeabi_v7a" to "armeabi-v7a",
        "armeabi" to "armeabi", "x86" to "x86", "x86_64" to "x86_64", "riscv64" to "riscv64"
    )
    val density = Regex("ldpi|mdpi|tvdpi|hdpi|xhdpi|xxhdpi|xxxhdpi|[0-9]+dpi")
    val language = Regex("[a-z]{2,3}(?:[-_]r?(?:[A-Z]{2}|[0-9]{3}))?")
    val qualifiers = splitIds.mapNotNull { id ->
        when {
            id.startsWith("config.") -> id.removePrefix("config.")
            ".config." in id -> id.substringAfterLast(".config.")
            else -> null
        }
    }.distinct()
    val title = listOf(info.title, info.version).filter { it.isNotBlank() }.joinToString(" ")
    val data = ApkmInfo(5, info.pkg, info.title, title, title, info.version, info.code.toString(),
        (info.minSdk ?: 1).toString(), expansions.map { it.name }.ifEmpty { null },
        qualifiers.mapNotNull(architectures::get), qualifiers.filter(density::matches),
        qualifiers.filter(language::matches).map { it.replace('_', '-').replace("-r", "-") })
    return archiveJson.encodeToJsonElement(data).jsonObject
}

internal fun saiMetadata(info: ManifestInfo, hasSplits: Boolean, apkBytes: Long): Map<String, JsonObject> {
    val v1 = SaiInfo(info.pkg, info.title, info.code, info.version, System.currentTimeMillis())
    // SAI defines only apk_files. OBB-aware installers discover expansions by filename.
    val v2 = v1.copy(meta_version = 2, split_apk = hasSplits, min_sdk = info.minSdk, target_sdk = info.targetSdk,
        backup_components = listOf(BackupComponent("apk_files", apkBytes)))
    return mapOf("meta.sai_v1.json" to archiveJson.encodeToJsonElement(v1).jsonObject,
        "meta.sai_v2.json" to archiveJson.encodeToJsonElement(v2).jsonObject)
}
