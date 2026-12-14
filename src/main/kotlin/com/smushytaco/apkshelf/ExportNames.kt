package com.smushytaco.apkshelf

import com.smushytaco.apkshelf.platform.DesktopPlatform

import java.nio.file.Path

private val safeDeviceId = Regex("[A-Za-z0-9_-]+")

private fun PlayTarget.exportDevice() = deviceId.takeIf { it.matches(safeDeviceId) } ?: "unknown"

// Group only devices that requested the same languages, preserving primary language order.
private fun List<PlayTarget>.exportLabel(limit: Int): String {
    if (isEmpty()) return "unknown"
    val groups = distinct().sortedWith(compareBy({ it.deviceId }, { it.tags })).groupBy { it.tags }
    val parts = groups.map { [tags, targets] ->
        targets.joinToString("+") { it.exportDevice() } + "-" + tags.replace(',', '+')
    }
    val full = parts.joinToString("__")
    if (full.length <= limit) return full

    // If even one group is too large, retain an example device and primary language.
    for (count in minOf(parts.size - 1, limit) downTo 1) {
        val short = parts.take(count).joinToString("__") + "__plus${parts.size - count}more"
        if (short.length <= limit) return short
    }
    val first = groups.values.first().first()
    val devices = distinctBy { it.deviceId }.size
    val locales = flatMap { it.languages }.distinct().size
    val device = first.exportDevice() + if (devices > 1) "+${devices - 1}more" else ""
    val language = first.languages.first().toLanguageTag() + if (locales > 1) "+${locales - 1}more" else ""
    return "$device-$language".takeIf { it.length <= limit } ?: "${devices}dev-${locales}lang"
}

internal fun Release.exportDestination(parent: Path, format: ExportFormat, os: DesktopPlatform = DesktopPlatform.current): Path {
    val extension = if (format == ExportFormat.FOLDER) "" else ".${format.name.lowercase()}"
    val suffix = "-${id.take(8)}$extension"
    // Reserve space for the longest child in a folder export as well as the destination itself.
    val child = if (format == ExportFormat.FOLDER) 1 + (components.maxOfOrNull { it.length } ?: 0) else 0
    val directory = parent.toAbsolutePath().normalize().toString().trimEnd('\\', '/')
    val limit = if (os == DesktopPlatform.WINDOWS) minOf(240, 259 - directory.length - 1 - child) else 240
    val budget = limit - suffix.length - code.toString().length - 2
    val label = targets.exportLabel(budget - minOf(36, pkg.length))
    val room = budget - label.length
    require(room >= minOf(8, pkg.length)) { tr("exports.shorterPath", pkg) }
    val name = if (pkg.length <= room) pkg else pkg.take(room / 2) + "~" + pkg.takeLast(room - room / 2 - 1)
    return parent.resolve("$name-$code-$label$suffix")
}
