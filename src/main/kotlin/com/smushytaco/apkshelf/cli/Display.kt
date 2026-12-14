@file:Suppress("kotlin:S1192")

package com.smushytaco.apkshelf.cli

import com.smushytaco.apkshelf.UpdateState
import com.smushytaco.apkshelf.platform.DesktopPlatform
import com.smushytaco.apkshelf.tr
import kotlinx.serialization.json.*

private val labels = mapOf(
    "id" to "cli.identifier", "icon" to "cli.icon", "screenshots" to "cli.screenshots",
    "restriction" to "cli.restriction", "email" to "play.emailAddress",
    "title" to "common.application", "package" to "play.package", "developer" to "common.developer",
    "code" to "common.versionCode", "version" to "common.version", "collection" to "details.collection",
    "targets" to "details.requestedDevicesAndLanguages", "target" to "details.requestedDevicesAndLanguages",
    "minSdk" to "common.minimumSdk", "targetSdk" to "common.targetSdk", "architectures" to "filters.nativeArchitecture",
    "splits" to "filters.splitApks", "split" to "details.splitApk", "expansions" to "filters.includesObbFiles",
    "added" to "details.added", "bytes" to "common.size", "folder" to "details.storageFolder",
    "files" to "details.filesStorage", "permissions" to "details.permissions", "sha256" to "details.sha256OfBaseApk",
    "shelf" to "settings.libraryFolder", "exports" to "settings.exportFolder", "jobs" to "settings.simultaneousDownloads",
    "adb" to "settings.adbExecutable", "displayLanguage" to "settings.displayLanguage",
    "releases" to "shelf.releases", "collections" to "shelf.allCollections", "applications" to "shelf.applications",
    "profile" to "profiles.savedProfile", "startup" to "profiles.automaticSignIn", "signedIn" to "play.signIn",
    "rating" to "play.ratingLabel", "description" to "play.aboutThisApp", "price" to "play.price", "free" to "play.free"
)

internal fun heading(key: String) = labels[key]?.let { tr(it) } ?: key
internal fun queueState(state: String) = when (state) {
    "paused" -> tr("downloads.paused")
    "queued" -> tr("downloads.queued")
    "cancelled" -> tr("common.cancelled")
    "failed" -> tr("app.actionFailed")
    "saved" -> tr("common.saved", tr("common.application"))
    "importing" -> tr("downloads.adding", tr("common.application"))
    "active" -> tr("cli.active")
    else -> tr("common.unknown")
}

private fun label(key: String, value: String): String = when (key) {
    "state" -> queueState(value)
    "update" -> UpdateState.entries.firstOrNull { it.name.equals(value, true) }?.label ?: tr("common.unknown")
    "status" -> when (value) {
        "added" -> tr("details.added")
        "removed" -> tr("cli.removed")
        "present" -> tr("cli.present")
        "unmanaged" -> tr("cli.unmanaged")
        "system" -> tr("settings.systemLanguage")
        else -> tr("common.unknown")
    }
    "protection" -> if (value == "password") tr("profiles.profilePassword") else when (DesktopPlatform.current) {
        DesktopPlatform.WINDOWS -> tr("profiles.windowsAccountDpapi")
        DesktopPlatform.MAC -> tr("profiles.appleKeychain")
        else -> tr("profiles.secretService")
    }
    "restriction" -> if (value.equals("AVAILABLE", true)) tr("cli.no") else "${tr("cli.yes")} ($value)"
    else -> value
}

internal fun human(value: JsonElement, key: String = ""): String = when (value) {
    JsonNull -> "—"
    is JsonObject -> value.entries.joinToString(" · ") { human(it.value, it.key) }
    is JsonArray -> value.joinToString(", ") { human(it) }.ifEmpty { "—" }
    is JsonPrimitive -> when {
        value.isString -> clean(label(key, value.content)).ifBlank { "—" }
        value.booleanOrNull != null -> tr(if (value.boolean) "cli.yes" else "cli.no")
        else -> value.content
    }
}
