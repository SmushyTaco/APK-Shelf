package com.smushytaco.apkshelf

import com.aurora.gplayapi.model.App
import javafx.beans.binding.Bindings
import javafx.scene.control.*
import javafx.scene.layout.VBox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private class VersionOption(val title: String, val code: Long? = null) {
    override fun toString() = title
}

internal fun ShelfApp.chooseVersion(item: App, current: Release? = null) {
    work(tr("versions.findingSavedVersions"), { library.all() }) { releases ->
        val saved = releases.filter { it.pkg == item.packageName }.sortedByDescending { it.code }
        val title = item.displayName.ifBlank { item.packageName }
        val form = VBox(14.0, row(label(item.packageName, "muted"), copyButton(tr("common.packageName"), item.packageName))).apply { prefWidth = 590.0 }
        val open = ButtonType(tr("versions.showOnShelf"), ButtonBar.ButtonData.LEFT)
        val download = ButtonType(tr("common.download"), ButtonBar.ButtonData.OK_DONE)
        val buttons = mutableListOf(ButtonType.CANCEL)
        val choices = ComboBox<String>()
        if (saved.isNotEmpty()) {
            choices.maxWidth = Double.MAX_VALUE
            choices.items.setAll(saved.map {
                listOf(it.version.ifBlank { tr("common.version") } + " (${it.code})", bytes(it.size),
                    localDate(it.added), it.collection).filter(String::isNotBlank).joinToString("  ·  ") +
                    "\n" + it.targetSummary
            })
            choices.visibleRowCount = 5
            choices.selectionModel.selectedIndexProperty().addListener { _, _, index ->
                choices.tooltip = saved.getOrNull(index.toInt())?.targets?.takeIf { it.isNotEmpty() }
                    ?.let { Tooltip(it.joinToString("\n")) }
            }
            choices.selectionModel.select(saved.indexOfFirst { it.id == current?.id }.coerceAtLeast(0))
            form.children.add(card(heading(tr("versions.savedVersions"), Glyph.SHELF), choices))
            buttons.add(open)
        }
        val latest = VersionOption(tr("versions.latestAvailable"))
        val manual = VersionOption(tr("versions.enterAVersionCode"))
        val versions = ComboBox<VersionOption>().apply {
            id = "download-version"
            accessibleText = tr("versions.versionToDownloadFromGoogle")
            promptText = tr("versions.chooseAVersion")
            maxWidth = Double.MAX_VALUE
            visibleRowCount = 8
            items.addAll(latest, manual)
            value = latest
        }
        val code = TextField().apply {
            promptText = tr("versions.numericGooglePlayVersionCode")
            visibleProperty().bind(versions.valueProperty().isEqualTo(manual))
            managedProperty().bind(visibleProperty())
        }
        val lookup = Button(tr("versions.loadHistory"))
        val note = label(tr("versions.loadHistorySharesThePackage"), "muted")
            .apply { isWrapText = true; minHeight = 38.0 }
        form.children.add(card(row(heading(tr("versions.googlePlayDownload"), Glyph.PLAY), spacer(), lookup),
            label(play.target.toString(), "muted").apply { isWrapText = true }, versions, code, note))
        buttons.add(download)
        val dialog = dialog<ButtonType>(tr("versions.title", title), form, buttons)
        code.visibleProperty().addListener { _, _, visible ->
            dialog.dialogPane.scene?.window?.sizeToScene()
            if (visible) code.requestFocus()
        }
        var request: Job? = null
        lookup.setOnAction {
            lookup.isDisable = true
            val previous = versions.value
            versions.items.setAll(latest, manual)
            versions.value = previous?.takeIf { it.code == null }
            versions.isDisable = true
            note.text = tr("versions.lookingUpVersionCodesOn")
            request = scope.launch {
                try {
                    val history = VersionHistory.lookup(item.packageName, dispatchers.io)
                    note.text = tr("versions.checkingGooglePlayForThis")
                    (val confirmed, val incomplete) = play.checkVersions(item.packageName, history) { index, total ->
                        note.text = tr("versions.progress", index, total)
                    }
                    val options = confirmed.map { (val code1 = code, val name) ->
                        val known = if (saved.any { (val code2 = code, val targets) -> code2 == code1 && play.target in targets }) "  ·  " + tr("play.onShelf") else ""
                        VersionOption("${name.ifBlank { tr("common.version") }}  ·  $code1$known", code1)
                    }
                    versions.items.setAll(buildList {
                        addAll(listOf(latest))
                        addAll(options)
                        add(manual)
                    })
                    versions.value = if (previous?.code == null) previous else options.firstOrNull { it.code == previous.code }
                    note.text = when {
                        incomplete -> tr("versions.stopped", options.size)
                        options.isEmpty() -> tr("versions.googlePlayConfirmedNoExact")
                        else -> tr("versions.confirmed", options.size)
                    }
                    lookup.text = tr("versions.refresh")
                    versions.isDisable = false
                    if (options.isNotEmpty()) versions.show()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    note.text = tr("versions.couldntVerifyVersionsTryAgain")
                } finally {
                    versions.isDisable = false
                    lookup.isDisable = false
                }
            }
        }
        dialog.setOnHidden { request?.cancel() }
        dialog.dialogPane.lookupButton(download).disableProperty().bind(Bindings.createBooleanBinding({
            versions.isDisable || versions.value == null ||
                (versions.value === manual && (code.text.trim().toLongOrNull() ?: 0L) !in 1L..2_100_000_000L)
        }, versions.disableProperty(), versions.valueProperty(), code.textProperty()))
        when (dialog.showAndWait().orElse(null)) {
            open -> showRelease(saved[choices.selectionModel.selectedIndex], releases)
            download -> downloads.enqueue(listOf(item), if (versions.value === manual) code.text.trim().toLong() else versions.value.code)
        }
    }
}

internal fun ShelfApp.checkUpdates() {
    work(tr("versions.checkingAllCollectionsOnGoogle"), {
        val report = play.checkShelf(library.all(), progress = ::say)
        library.recordDevelopers(report)
        report to library.all()
    }) { [report, all] ->
        val (updates, failures) = report
        onUpdateReport(report, all)
        if (failures.isNotEmpty()) {
            val errorText = TextArea(failures.joinToString("\n\n")).apply {
                isEditable = false; isWrapText = true; prefRowCount = 6; prefWidth = 520.0
            }
            dialog<ButtonType>(tr("versions.someDevicesCouldntBeChecked"), errorText).showAndWait()
        }
        if (updates.isEmpty()) {
            if (failures.isEmpty()) alert(tr("common.checkUpdates"), tr("versions.googlePlayOfferedNoNewer"))
            return@work
        }
        val table = TableView<PlayUpdate>().apply {
            id = "updates-table"
            columns.setAll(
                column(tr("common.application"), 185.0) { it.offer.displayName.ifBlank { it.offer.packageName } },
                targetColumn { listOf(it.store.target) },
                column(tr("play.onShelf"), 145.0) { it.archived.run { "$version ($code)" } },
                column(tr("nav.play"), 145.0) { it.offer.run { "$versionName ($versionCode)" } }
            )
            columnResizePolicy = TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN
            prefWidth = 800.0
            prefHeight = (60.0 + 52 * updates.size).coerceAtMost(360.0)
            items.setAll(updates)
            selectionModel.selectionMode = SelectionMode.MULTIPLE
            selectionModel.selectAll()
        }
        val selected = table.selectionModel.selectedItems
        val download = ButtonType(tr("common.download"), ButtonBar.ButtonData.OK_DONE)
        val form = VBox(12.0, label(tr("versions.eachUpdateUsesTheDevice"), "muted"), table)
        val dialog = dialog<ButtonType>(tr("versions.availableUpdates", updates.size), form, listOf(ButtonType.CANCEL, download))
        dialog.dialogPane.lookupButton(download).disableProperty().bind(Bindings.isEmpty(selected))
        if (dialog.showAndWait().orElse(null) == download) {
            selected.toList().forEach { (val offer, val store1 = store) ->
                downloads.enqueue(listOf(offer), offer.versionCode,
                    store1
                ) }
        }
    }
}
