package com.smushytaco.apkshelf.cli

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.ClassDiscriminatorMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject

// Rows have a known schema per command. Do not add polymorphic tags to the wire format.
@OptIn(ExperimentalSerializationApi::class)
internal val responseJson = Json { classDiscriminatorMode = ClassDiscriminatorMode.NONE }

@Serializable internal sealed interface ResultRow
internal fun ResultRow.columns() = responseJson.encodeToJsonElement<ResultRow>(this).jsonObject

@Serializable internal data class TextResult(val text: String) : ResultRow
@Serializable internal data class LanguageResult(val tag: String?, val label: String) : ResultRow
@Serializable internal data class DeviceResult(val id: String, val name: String) : ResultRow
@Serializable internal data class SettingsResult(val shelf: String, val exports: String?, val jobs: Int,
    val adb: String?, val displayLanguage: String?) : ResultRow
@Serializable internal data class ProfileResult(val name: String, val protection: String, val startup: Boolean) : ResultRow
@Serializable internal data class SessionResult(val signedIn: Boolean, val profile: String?, val email: String?,
    val target: TargetResult) : ResultRow
@Serializable internal data class DeletedProfile(val name: String) : ResultRow
@Serializable internal data class StartupResult(val startup: String?) : ResultRow
@Serializable internal data class HistoryResult(val code: Long, val version: String, val onShelf: Boolean,
    val target: TargetResult) : ResultRow
@Serializable internal data class StatsResult(val applications: Int, val releases: Int, val bytes: Long,
    val collections: List<String>) : ResultRow
@Serializable internal data class ManifestResult(@SerialName("package") val pkg: String, val code: Long,
    val version: String, val title: String, val split: String?, val permissions: List<String>,
    val minSdk: Int?, val targetSdk: Int?) : ResultRow
@Serializable internal data class FileResult(val name: String, val bytes: Long) : ResultRow
@Serializable internal data class PathResult(val path: String, val id: String? = null, val size: Int? = null,
    val bytes: Int? = null) : ResultRow
@Serializable internal data class ShelfChange(val id: String, val collection: String? = null) : ResultRow
@Serializable internal data class SerialResult(val serial: String) : ResultRow
@Serializable internal data class InstallResult(val id: String, val serial: String) : ResultRow
@Serializable internal data class AddressResult(val address: String) : ResultRow
@Serializable internal data class ShareResult(val url: String, val seconds: Int?, val qr: String?) : ResultRow
@Serializable internal data class PathStatus(val path: String, val status: String) : ResultRow
@Serializable internal data class LinkResult(val path: String, val changed: Boolean, val onPath: Boolean,
    val shell: String?) : ResultRow
