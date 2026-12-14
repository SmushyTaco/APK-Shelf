package com.smushytaco.apkshelf.cli

import com.smushytaco.apkshelf.platform.DesktopPlatform
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.util.*
import java.util.concurrent.TimeUnit

internal fun sortKey(command: String, field: String): String {
    val columns = when (command) {
        "contents" -> "name bytes"
        "list", "versions" -> "title package version code developer added bytes collection device targets minSdk targetSdk id"
        else -> "title package developer version code restriction" + when (command) {
            "details" -> " bytes rating price"
            "updates" -> " device archivedCode"
            else -> ""
        }
    }
    return columns.split(' ').firstOrNull { it.equals(field, true) } ?: invalid("--sort ($columns)")
}

internal fun MutableList<ResultRow>.sortByColumn(field: String, descending: Boolean) {
    fun key(row: JsonObject): JsonPrimitive? {
        val value = if (field != "device") row[field] else {
            val target = row["target"] ?: (row["targets"] as? JsonArray)?.firstOrNull()
            (target as? JsonObject)?.get("name")
        }
        return when (value) {
            null, JsonNull -> null
            is JsonPrimitive -> value
            else -> JsonPrimitive(human(value))
        }
    }
    val keys = java.util.IdentityHashMap<ResultRow, JsonPrimitive?>()
    forEach { keys[it] = key(it.columns()) }
    val comparison = Comparator<ResultRow> { x, y ->
        val a = keys[x]
        val b = keys[y]
        val n = a?.takeUnless { it.isString }?.content?.toBigDecimalOrNull()
        val m = b?.takeUnless { it.isString }?.content?.toBigDecimalOrNull()
        if (n != null && m != null) n.compareTo(m)
        else compareValues(a?.content?.lowercase(Locale.ROOT), b?.content?.lowercase(Locale.ROOT))
    }
    sortWith(if (descending) comparison.reversed() else comparison)
}

internal fun copyText(text: String) {
    if (DesktopPlatform.current == DesktopPlatform.WINDOWS) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        return
    }
    // On Linux the clipboard owner has to survive the command process.
    val programs = when (DesktopPlatform.current) {
        DesktopPlatform.MAC -> listOf(listOf("/usr/bin/pbcopy"))
        else -> buildList {
            if (!System.getenv("WAYLAND_DISPLAY").isNullOrBlank()) add(listOf("wl-copy"))
            add(listOf("xclip", "-selection", "clipboard"))
            add(listOf("xsel", "--clipboard", "--input"))
        }
    }
    for (args in programs) {
        val process = try {
            ProcessBuilder(args).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        } catch (_: java.io.IOException) { continue }
        try {
            process.outputStream.use { it.write(text.encodeToByteArray()) }
            if (process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0) return
        } finally { if (process.isAlive) process.destroyForcibly() }
    }
    throw java.io.IOException()
}
