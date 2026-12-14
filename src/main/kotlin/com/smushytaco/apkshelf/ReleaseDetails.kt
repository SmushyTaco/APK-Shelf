@file:Suppress("kotlin:S1192")

package com.smushytaco.apkshelf

import javafx.animation.PauseTransition
import javafx.application.Platform
import javafx.collections.FXCollections
import javafx.collections.transformation.FilteredList
import javafx.geometry.Pos
import javafx.scene.Node
import javafx.scene.control.*
import javafx.scene.input.Clipboard
import javafx.scene.input.ClipboardContent
import javafx.scene.input.KeyCode
import javafx.scene.layout.*
import javafx.stage.DirectoryChooser
import javafx.stage.Screen
import javafx.util.Duration
import kotlin.io.path.fileSize
import kotlin.io.path.name
import kotlin.io.path.walk

internal data class Component(val name: String, val size: Long) {
    val type get() = when {
        name == "base.apk" -> tr("details.baseApk")
        name.endsWith(".obb", true) -> tr("details.expansion")
        else -> tr("details.splitApk")
    }
}

internal data class Details(
    val info: ManifestInfo, val files: List<Component>, val entries: List<String>,
    val folder: String, val checksum: String
)

internal fun Library.releaseDetails(release: Release): Details {
    val base = base(release)
    val files = files(release).map { Component(it.name, it.fileSize()) }
    val entries = base.readZip { root -> root.walk().map { it.zipName }.sorted().toList() }
    return Details(inspectApk(base), files, entries, base.parent.toAbsolutePath().toString(), digest(base))
}

internal fun ShelfApp.showDetails(release: Release, icons: ShelfIcons) = work(tr("details.readingPackageDetails"), {
    library.releaseDetails(release)
}) { data ->
    val heading = VBox(3.0, label(release.title, "release-name").apply { tooltip = Tooltip(text) },
        row(label(release.pkg, "muted"), copyButton(tr("common.packageName"), release.pkg), gap = 5.0)
    ).apply { HBox.setHgrow(this, Priority.ALWAYS); minWidth = 0.0 }
    val count = data.files.size
    val total = VBox(3.0, label(bytes(release.size), "release-size"),
        label(tr("details.files", count), "muted")
    ).apply { alignment = Pos.CENTER_RIGHT; minWidth = Region.USE_PREF_SIZE }
    val header = row(icons.badge(release), heading, total, gap = 15.0)
    val tabs = TabPane().apply {
        tabClosingPolicy = TabPane.TabClosingPolicy.UNAVAILABLE
        VBox.setVgrow(this, Priority.ALWAYS)
        minHeight = 230.0
    }
    val bounds = Screen.getScreensForRectangle(stage.x, stage.y, stage.width, stage.height)
        .firstOrNull()?.visualBounds ?: Screen.getPrimary().visualBounds
    val panel = VBox(15.0, header, tabs).apply {
        prefWidth = 714.0.coerceAtMost(bounds.width - 48)
        prefHeight = 524.0.coerceAtMost(bounds.height - 130)
    }
    val dialog = dialog<ButtonType>(tr("details.releaseDetails"), panel).apply {
        isResizable = true
        dialogPane.headerText = null
        dialogPane.styleClass.add("release-details")
    }
    tabs.tabs.setAll(
        Tab(tr("details.overview"), overview(release, data.info)),
        Tab(tr("details.filesStorage"), storage(data)),
        Tab(tr("details.permissions"), searchableList(data.info.permissions)),
        Tab(tr("details.baseApkContents"), searchableList(data.entries) { selected ->
            val destination = DirectoryChooser().apply {
                title = tr("details.extractFilesFromBaseApk")
                initialDirectory = settings.exports?.toFile()?.takeIf { it.isDirectory } ?: exportDirectory()
            }.showDialog(dialog.dialogPane.scene.window) ?: return@searchableList
            dialog.close()
            Platform.runLater {
                work(tr("details.extractingApkContents"), { extractApk(library.base(release), destination.toPath(), selected) }) {
                    say(tr("details.extractedTo", it))
                }
            }
        })
    )
    dialog.showAndWait()
}

internal fun copyButton(what: String, value: String) = Button().apply {
    styleClass.add("detail-copy")
    val copy = icon("M1 1h10v2H3v8H1z M5 5h10v11H5z M7 7v7h6V7z")
    graphic = copy
    accessibleText = tr("details.copy", what)
    tooltip = Tooltip(accessibleText)
    val reset = PauseTransition(Duration.seconds(1.6))
    reset.setOnFinished { graphic = copy; tooltip.text = accessibleText }
    setOnAction {
        val copied = Clipboard.getSystemClipboard().setContent(ClipboardContent().apply { putString(value) })
        if (copied) graphic = icon("M1 8l2-2 4 4 7-8 2 2-9 10z")
        tooltip.text = if (copied) tr("details.copied") else tr("details.couldntCopy", what)
        reset.playFromStart()
    }
}

private fun field(name: String, value: String, copy: Boolean = false): Node {
    val text = VBox(4.0, label(name, "detail-key"), label(value, "detail-value").apply {
        isWrapText = true
        minHeight = Region.USE_PREF_SIZE
        if (copy) tooltip = Tooltip(value)
    }).apply { minWidth = 0.0; HBox.setHgrow(this, Priority.ALWAYS) }
    if (!copy) return text
    return row(text, copyButton(name, value)).apply {
        text.prefWidthProperty().bind(widthProperty().subtract(40))
    }
}

private fun overview(release: Release, info: ManifestInfo): Node {
    val added = localDate(release.added, time = true)
    val facts = GridPane().apply {
        styleClass.add("detail-facts")
        hgap = 18.0
        vgap = 18.0
        repeat(3) { columnConstraints.add(ColumnConstraints().apply { percentWidth = 100.0 / 3 }) }
        addRow(0, field(tr("common.version"), release.version.ifBlank { tr("common.unknown") }), field(tr("common.versionCode"), release.code.toString()),
            field(tr("details.collection"), release.collection.ifBlank { tr("details.unfiled") }))
        addRow(1, field(tr("common.minimumSdk"), info.minSdk?.toString() ?: tr("common.unknown")),
            field(tr("common.targetSdk"), info.targetSdk?.toString() ?: tr("common.unknown")), field(tr("details.added"), added))
    }
    val devices = VBox().apply {
        styleClass.add("detail-devices")
        if (release.targets.isEmpty()) children.add(label(tr("details.noDeviceInformationRecorded"), "muted").apply {
            styleClass.add("detail-device")
        })
        for (target in release.targets) {
            val device = label(target.deviceName).apply { isWrapText = true; minWidth = 0.0 }
            val tags = label(target.languageSummary, "detail-tags").apply { isWrapText = true }
            tags.maxWidthProperty().bind(widthProperty().multiply(0.45))
            children.add(row(device, spacer(), tags).apply { styleClass.add("detail-device") })
        }
    }
    val body = VBox(14.0, label(tr("details.releaseInformation"), "detail-section"), facts,
        label(tr("details.requestedDevicesAndLanguages"), "detail-section"), devices)
    return ScrollPane(body).apply {
        isFitToWidth = true
        styleClass.add("detail-scroll")
    }
}

private fun storage(data: Details): Node {
    val files = TableView<Component>().apply {
        columns.setAll(column<Component>(tr("details.file"), 360.0) { it.name }, column<Component>(tr("details.type"), 125.0) { it.type },
            column<Component>(tr("common.size"), 105.0) { bytes(it.size) }.apply {
                styleClass.add("file-size")
                style = "-fx-alignment: center-right;"
                isSortable = false
            })
        columns.drop(1).forEach { it.isResizable = false }
        columnResizePolicy = TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN
        items.setAll(data.files)
        VBox.setVgrow(this, Priority.ALWAYS)
    }
    val location = VBox(12.0, field(tr("details.storageFolder"), data.folder, true),
        field(tr("details.sha256OfBaseApk"), data.checksum, true)).apply { styleClass.add("detail-facts") }
    return VBox(12.0, files, location)
}

private fun searchableList(values: List<String>, extract: ((Set<String>) -> Unit)? = null): Node {
    val contents = extract != null
    val matches = FilteredList(FXCollections.observableArrayList(values))
    val list = ListView(matches).apply {
        styleClass.add("detail-list")
        selectionModel.selectionMode = SelectionMode.MULTIPLE
        setOnKeyPressed { event ->
            if (event.isShortcutDown && event.code == KeyCode.C && !selectionModel.isEmpty) {
                val text = selectionModel.selectedItems.joinToString("\n")
                Clipboard.getSystemClipboard().setContent(ClipboardContent().apply { putString(text) })
                event.consume()
            }
        }
        placeholder = label(if (!contents && values.isEmpty()) tr("details.noPermissionsDeclared") else tr("common.noMatches"), "muted")
        VBox.setVgrow(this, Priority.ALWAYS)
    }
    val count = label("", "muted")
    fun updateCount() {
        count.text = if (matches.size == values.size) tr("details.total", values.size) else tr("details.showing", matches.size, values.size)
    }
    updateCount()
    val search = TextField().apply {
        promptText = if (contents) tr("details.searchFilesInBaseApk") else tr("details.searchPermissions")
        accessibleText = promptText
        HBox.setHgrow(this, Priority.ALWAYS)
        textProperty().addListener { _, _, text ->
            list.selectionModel.clearSelection()
            val query = text.trim()
            matches.setPredicate { it.contains(query, ignoreCase = true) }
            updateCount()
        }
    }
    return VBox(12.0, row(searchBox(search), count, gap = 16.0), list).apply {
        if (extract != null) {
            val selected = list.selectionModel.selectedItems
            val unpack = action(tr("details.extractAllFiles")) { extract(selected.toSet()) }
            fun updateAction() {
                val filtered = search.text.isNotBlank()
                unpack.text = if (selected.isEmpty() && !filtered) tr("details.extractAllFiles") else tr("details.extractSelected")
                unpack.isDisable = values.isEmpty() || (filtered && selected.isEmpty())
            }
            selected.addListener(javafx.beans.InvalidationListener { updateAction() })
            search.textProperty().addListener { _ -> updateAction() }
            updateAction()
            children.add(row(label(tr("details.unpacksFilesAndDecodesAndroid"), "muted"), spacer(), unpack))
        }
    }
}
