package com.smushytaco.apkshelf.cli

import com.aurora.gplayapi.model.App
import com.smushytaco.apkshelf.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.*
import java.nio.file.Path

internal inline fun <T> online(action: () -> T): T = try {
    action()
} catch (e: CancellationException) {
    throw e
} catch (e: Failure) {
    throw e
} catch (_: Exception) {
    throw Failure(5, "Google Play  ·  ${tr("app.actionFailed")}")
}

@Serializable private data class AppResult(
    @SerialName("package") val pkg: String, val title: String, val developer: String,
    val version: String, val code: Long, val restriction: String,
    val page: Int? = null, val hasMore: Boolean? = null, val bytes: Long? = null,
    val rating: Double? = null, val free: Boolean? = null, val price: String? = null,
    val description: String? = null, val icon: String? = null, val screenshots: List<String>? = null,
    val id: String? = null, val archivedCode: Long? = null, val target: TargetResult? = null
) : ResultRow

private fun App.summary() = AppResult(packageName, displayName,
    developerName, versionName, versionCode, restriction.toString())

private fun Invocation.packages(): List<String> {
    val result = (words + a["file"]?.let { packageList(Path.of(it)) }.orEmpty()).distinct()
    if (result.isEmpty() || result.any { it.isBlank() }) throw Failure(2, tr("play.enterOnePackageNamePer"))
    return result
}

internal suspend fun pages(first: SearchPage, start: Int, count: Int, emit: (Int, SearchPage) -> Unit) {
    var page = first
    var index = 1
    while (true) {
        if (index >= start) emit(index, page)
        if (index - start >= count - 1 || index == Int.MAX_VALUE) return
        page = page.next?.invoke() ?: return
        index++
    }
}

internal suspend fun Invocation.checkUpdates(store: PlayStore, releases: List<Release>): UpdateReport {
    val report = online { store.checkShelf(releases, progress = output::progress) }
    library.recordDevelopers(report)
    for (target in updateGroups(releases, store.target).keys - report.offers.keys) {
        output.error(5, tr("updates.failed"), target.toString())
    }
    return report
}

internal suspend fun Invocation.catalog() {
    when (a.name) {
        "search" -> {
            val start = a.number("page") ?: 1
            val count = if (a["pages"] == "all") Int.MAX_VALUE else a.number("pages") ?: 1
            val term = words.joinToString(" ").trim().ifEmpty { invalid("TEXT") }
            val store = play()
            online {
                pages(store.search(term), start, count) { index, page ->
                    page.apps.forEach { output.row(it.summary().copy(page = index, hasMore = page.next != null)) }
                }
            }
        }
        "details" -> {
            val names = packages()
            val store = play()
            batch(names) { pkg ->
                val app = online { store.details(pkg) }
                if (app.packageName != pkg) missing(pkg)
                output.row(app.summary().copy(bytes = app.size, rating = app.rating.average.toDouble(),
                    free = app.isFree, price = app.price, description = app.plainDescription(),
                    icon = app.iconArtwork.url, screenshots = app.screenshots.map { it.url }))
            }
        }
        "purchases" -> {
            val offset = a.number("offset", 0..Int.MAX_VALUE) ?: 0
            val store = play()
            if (store.session == null) throw Failure(4, tr("play.signIn"))
            online { store.purchases(offset) }.forEach { output.row(it.summary()) }
        }
        "history" -> {
            val pkg = words.single()
            val store = play()
            val saved = library.all().filter { (val pkg1 = pkg, val targets) -> pkg1 == pkg && store.target in targets }.map { it.code }.toSet()
            (val confirmed, val incomplete) = online {
                store.checkVersions(pkg, VersionHistory.lookup(pkg, dispatchers.io)) { index, total ->
                    output.progress(tr("versions.progress", index, total))
                }
            }
            for ((val code, val name) in confirmed) output.row(HistoryResult(
                code, name,
                code in saved, store.target.fields()))
            if (incomplete) output.error(5, tr("versions.stopped", confirmed.size))
        }
        "download" -> {
            val names = if (words.isEmpty() && !a.has("file") && (a.has("listen") || a.has("interactive"))) emptyList() else packages()
            val code = a["version-code"]?.let { it.toLongOrNull()?.takeIf { n -> n in 1L..2_100_000_000L } ?: invalid("--version-code") }
            val store = play()
            downloads(names.map { Download(it, code, store) }, store)
        }
        "update", "updates" -> {
            val all = library.all()
            for (key in words) if (all.none { (val id, val pkg) -> pkg == key || id == key }) missing(key)
            val languages = a["target-languages"]?.let {
                try { parseLanguages(it) } catch (_: Exception) { invalid("--target-languages") }
            }
            val device = a["device"]
            val store = play()
            // A release can represent several identical deliveries. Select the requested targets,
            // retaining the newest local version for each target even when given an older ID.
            val selected = all.filter { (val id, val pkg) -> words.isEmpty() || id in words || pkg in words }
            val groups = updateGroups(all, store.target)
            val targets = updateGroups(selected, store.target).filterKeys { (val deviceId, val languages1 = languages) ->
                (device == null || device == deviceId) && (languages == null || languages == languages1)
            }.flatMap { [target, packages] ->
                packages.keys.map { groups.getValue(target).getValue(it).copy(targets = listOf(target)) }
            }
            if (targets.isEmpty() && (device != null || languages != null)) missing(tr("details.requestedDevicesAndLanguages"))
            val report = checkUpdates(store, targets)
            if (words.isEmpty() && device == null && languages == null && a.name == "updates")
                shell?.lastCheck = LastCheck(store, report)
            val updates = report.updates
            if (a.name == "update") downloads(updates.map { (val offer, val store1 = store) ->
                Download(
                    offer.packageName, offer.versionCode,
                    store1
                ) }, store)
            else updates.forEach { (archived, offer, store) ->
                output.row(offer.summary().copy(id = archived.id, archivedCode = archived.code, target = store.target.fields()))
            }
        }
    }
}
