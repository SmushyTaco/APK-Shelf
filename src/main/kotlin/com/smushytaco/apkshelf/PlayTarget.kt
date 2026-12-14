package com.smushytaco.apkshelf

import java.util.*

/** A Play request, independent of the account and of the files Play ultimately sent. */
data class PlayTarget(val deviceId: String, val languages: List<Locale>) {
    init { require(languages.isNotEmpty() && languages.distinct().size == languages.size) }
    val tags get() = languages.joinToString(",") { it.toLanguageTag() }
    val deviceName get() = playDevices.find { it.id == deviceId }?.toString() ?: deviceId
    val languageSummary get() = languages.joinToString(", ") { it.toLanguageTag() }
    override fun toString() = "$deviceName  ·  $languageSummary"
}

internal fun parseLanguages(tags: String): List<Locale> = tags.split(',').map { input ->
    val tag = input.trim()
    require(tag.isNotEmpty()) { tr("play.enterALanguageTagSuch") }
    Locale.Builder().setLanguageTag(tag).build()
}.distinct()

internal fun deviceSummary(targets: List<PlayTarget>): String {
    val devices = targets.distinctBy { it.deviceId }
    return when (devices.size) {
        0 -> tr("common.unknown")
        1 -> devices.first().deviceName
        else -> tr("play.multipleDevices", devices.size)
    }
}

internal val Release.targetSummary: String get() = when (targets.size) {
    0 -> tr("common.unknown")
    1 -> targets.first().toString()
    else -> targets.take(3).joinToString("\n") + if (targets.size > 3) "\n" + tr("play.moreTargets", targets.size - 3) else ""
}

internal fun Release.matchesDevice(id: String?) = when (id) {
    null -> true
    "" -> targets.isEmpty()
    else -> targets.any { it.deviceId == id }
}
