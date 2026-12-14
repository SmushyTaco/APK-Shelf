package com.smushytaco.apkshelf

import com.aurora.gplayapi.model.Restriction
import javafx.scene.control.ButtonBar
import javafx.scene.control.ButtonType
import javafx.scene.control.ComboBox
import javafx.scene.control.Control
import javafx.scene.layout.HBox
import javafx.scene.layout.Priority
import javafx.scene.layout.VBox
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.walk

private val nativeLibrary = Regex("lib/([A-Za-z0-9_.-]+)/[^/]+\\.so")

internal fun nativeArchitectures(apks: List<Path>) = sortedSetOf<String>().apply {
    for (path in apks) path.readZip { root ->
        val lib = root.resolve("lib")
        if (!lib.isDirectory()) return@readZip
        for (entry in lib.walk()) {
            val match = nativeLibrary.matchEntire(entry.zipName) ?: continue
            add(match.groupValues[1])
        }
    }
}

internal enum class Installation(private val key: String) {
    ANY("filters.allTypes"), SINGLE("filters.standaloneApk"), SPLIT("filters.splitApks"), EXPANSION("filters.includesObbFiles");
    val label get() = tr(key)
    override fun toString() = label
}

internal enum class UpdateState(private val key: String) {
    ANY("filters.allReleases"), AVAILABLE("filters.updateAvailable"), CURRENT("filters.noNewerVersion"), UNKNOWN("filters.notVerified");
    val label get() = tr(key)
    override fun toString() = label
}

internal class LastCheck(store: PlayStore, report: UpdateReport) {
    private val current = store.target
    private val versions = report.offers.mapValues { [_, offers] ->
        offers.filterValues { (val restriction, val versionCode) -> restriction == Restriction.AVAILABLE && versionCode > 0 }.mapValues { it.value.versionCode }
    }

    fun state(release: Release, device: String?): UpdateState {
        val targets = release.targets.ifEmpty { listOf(current) }
            .filter { device.isNullOrEmpty() || it.deviceId == device }
        val codes = targets.mapNotNull { versions[it]?.get(release.pkg) }
        return when {
            codes.any { it > release.code } -> UpdateState.AVAILABLE
            codes.isEmpty() || codes.size < targets.size -> UpdateState.UNKNOWN
            else -> UpdateState.CURRENT
        }
    }
}

internal data class ShelfFilters(
    val developer: String? = null, val architecture: String? = null, val minSdk: Int? = null,
    val targetSdk: Int? = null, val type: Installation = Installation.ANY, val updates: UpdateState = UpdateState.ANY
) {
    val count get() = listOf(developer != null, architecture != null, minSdk != null, targetSdk != null,
        type != Installation.ANY, updates != UpdateState.ANY).count { it }

    fun matches(release: Release, checked: LastCheck?, device: String?): Boolean {
        if (developer != null && !release.developer.equals(developer, true)) return false
        if (architecture != null) {
            val abis = release.architectures ?: return false
            if (architecture.isEmpty() && abis.isNotEmpty() || architecture.isNotEmpty() && architecture !in abis) return false
        }
        if (minSdk != null && minSdk != (release.minSdk ?: -1)) return false
        if (targetSdk != null && targetSdk != (release.targetSdk ?: -1)) return false
        if (updates != UpdateState.ANY && updates != (checked?.state(release, device) ?: UpdateState.UNKNOWN)) return false
        return when (type) {
            Installation.ANY -> true
            Installation.SINGLE -> !release.hasMultipleFiles
            Installation.SPLIT -> release.hasSplits
            Installation.EXPANSION -> release.hasExpansions
        }
    }

    fun accepts(release: Release, checked: LastCheck?, device: String?, group: String?, query: String): Boolean =
        release.matchesDevice(device) && matches(release, checked, device) && (group == null || release.collection == group) &&
            (release.pkg.contains(query, true) || release.developer.contains(query, true) ||
                release.title.contains(query, true) || release.version.contains(query, true) ||
                release.targets.any { it.toString().contains(query, true) })
}

private class Option<out T>(val value: T, val label: String) {
    override fun toString() = label
}

internal fun ShelfApp.chooseFilters(releases: List<Release>, filters: ShelfFilters): ShelfFilters? {
    fun <T> picker(id: String, values: List<Option<T>>, selected: T) = ComboBox<Option<T>>().apply {
        this.id = id
        items.setAll(values)
        value = values.find { it.value == selected } ?: values.first()
        maxWidth = Double.MAX_VALUE
        minWidth = 0.0
    }
    fun field(title: String, control: Control) = VBox(6.0, label(title).apply { labelFor = control }, control)
        .apply { prefWidth = 250.0; minWidth = 0.0; HBox.setHgrow(this, Priority.ALWAYS) }
    val developers = buildList {
        add(Option<String?>(null, tr("filters.allDevelopers")))
        add(Option<String?>("", tr("filters.unknownDeveloper")))
        (releases.map { it.developer } + listOfNotNull(filters.developer)).filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }.sortedWith(String.CASE_INSENSITIVE_ORDER).forEach { add(Option(it, it)) }
    }
    var chosen = developers.find { it.value == filters.developer } ?: developers.first()
    val developer = searchDropdown("filter-developer", tr("common.developer"), "developer", tr("filters.searchDevelopers"),
        { search -> developers.filter { it.label.contains(search.trim(), true) } }
    ) { chosen = it; text = it.label }.apply { text = chosen.label; minWidth = 0.0 }
    val abis = buildList {
        add(Option<String?>(null, tr("filters.allArchitectures")))
        add(Option<String?>("", tr("filters.noNativeLibraries")))
        (releases.flatMap { it.architectures.orEmpty() } + listOfNotNull(filters.architecture))
            .filter { it.isNotBlank() }.distinct().sorted().forEach { add(Option(it, it)) }
    }
    val abi = picker("filter-abi", abis, filters.architecture)
    fun levels(values: List<Int?>) = buildList {
        add(Option<Int?>(null, tr("filters.allLevels")))
        add(Option<Int?>(-1, tr("common.unknown")))
        values.filterNotNull().filter { it >= 0 }.distinct().sorted().forEach { add(Option(it, tr("filters.api", it))) }
    }
    val minimum = picker("filter-minimum", levels(releases.map { it.minSdk } + filters.minSdk), filters.minSdk)
    val target = picker("filter-target", levels(releases.map { it.targetSdk } + filters.targetSdk), filters.targetSdk)
    val type = picker("filter-type", Installation.entries.map { Option(it, it.label) }, filters.type)
    val updates = picker("filter-updates", UpdateState.entries.map { Option(it, it.label) }, filters.updates)
    val form = VBox(14.0, card(
        row(field(tr("common.developer"), developer), field(tr("filters.nativeArchitecture"), abi), gap = 16.0),
        row(field(tr("common.minimumSdk"), minimum), field(tr("common.targetSdk"), target), gap = 16.0),
        row(field(tr("filters.installationType"), type), field(tr("filters.updateStatus"), updates), gap = 16.0)),
        label(tr("filters.checkUpdatesRefreshesDeveloperNames"), "muted")
            .apply { isWrapText = true }).apply { prefWidth = 600.0 }
    val apply = ButtonType(tr("filters.applyFilters"), ButtonBar.ButtonData.OK_DONE)
    val reset = ButtonType(tr("filters.resetFilters"), ButtonBar.ButtonData.LEFT)
    val prompt = dialog<ButtonType>(tr("filters.advancedFilters"), form, listOf(reset, ButtonType.CANCEL, apply))
    return when (prompt.showAndWait().orElse(null)) {
        apply -> ShelfFilters(chosen.value, abi.value.value, minimum.value.value, target.value.value, type.value.value, updates.value.value)
        reset -> ShelfFilters()
        else -> null
    }
}
