package com.smushytaco.apkshelf

import com.aurora.gplayapi.model.App
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.io.path.readLines

internal fun packageList(path: java.nio.file.Path) =
    path.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }

internal fun Library.recordDevelopers(report: UpdateReport) =
    recordDevelopers(report.offers.values.flatMap { it.values }.filter { it.developerName.isNotBlank() }
        .associate { (val packageName, val developerName) -> packageName to developerName })

internal data class PlayUpdate(val archived: Release, val offer: App, val store: PlayStore)
internal data class UpdateReport(val updates: List<PlayUpdate>, val failures: List<String>,
                                 val offers: Map<PlayTarget, Map<String, App>>)

// Older and manually imported files have no recorded target. Use the current one for those.
internal fun updateGroups(releases: List<Release>, current: PlayTarget): Map<PlayTarget, Map<String, Release>> {
    val groups = linkedMapOf<PlayTarget, MutableList<Release>>()
    for (release in releases) {
        for (target in release.targets.ifEmpty { listOf(current) }) {
            groups.getOrPut(target) { mutableListOf() }.add(release)
        }
    }
    return groups.mapValues { latestReleases(it.value) }
}

internal suspend fun PlayStore.checkShelf(
    releases: List<Release>,
    progress: (String) -> Unit = {},
    lookup: suspend (PlayStore, List<String>) -> List<App> = { store, packages -> store.details(packages) }
): UpdateReport {
    val updates = mutableListOf<PlayUpdate>()
    val failures = mutableListOf<String>()
    val checked = mutableMapOf<PlayTarget, Map<String, App>>()
    val groups = updateGroups(releases, target)
    // Device check-ins can be shared by groups that differ only in extra split languages.
    val sessions = mutableMapOf((profile to locale) to this)
    for ([index, entry] in groups.entries.withIndex()) {
        currentCoroutineContext().ensureActive()
        val [request, latest] = entry
        progress(tr("updates.progress", index + 1, groups.size, request))
        try {
            val key = request.deviceId to request.languages.first()
            val store = (sessions[key] ?: this).forTarget(request)
            sessions[key] = store
            val offers = lookup(store, latest.keys.toList())
            checked[request] = offers.associateBy { it.packageName }
            for (offer in availableUpdates(latest, offers)) {
                updates.add(PlayUpdate(latest.getValue(offer.packageName), offer, store))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failures.add("$request — ${e.localizedMessage?.take(160) ?: tr("updates.failed")}")
        }
    }
    return UpdateReport(updates, failures, checked)
}
