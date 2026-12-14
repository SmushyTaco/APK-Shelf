package com.smushytaco.apkshelf

import com.aurora.gplayapi.model.App
import javafx.beans.binding.Bindings
import javafx.beans.property.ReadOnlyStringWrapper
import javafx.geometry.Pos
import javafx.scene.control.*
import javafx.scene.image.Image
import javafx.scene.image.ImageView
import javafx.scene.input.Clipboard
import javafx.scene.input.ClipboardContent
import javafx.scene.input.TransferMode
import javafx.scene.layout.*
import javafx.stage.DirectoryChooser
import javafx.stage.FileChooser
import kotlinx.coroutines.ensureActive
import java.io.File
import java.net.Inet4Address
import java.nio.file.Path

internal fun <T> column(title: String, width: Double, value: (T) -> String) =
    TableColumn<T, String>(title).apply {
        prefWidth = width
        setCellValueFactory { ReadOnlyStringWrapper(value(it.value)) }
    }

internal fun exportDirectory(): File? = com.smushytaco.apkshelf.platform.PlatformDirectories().downloads()?.toFile()

internal fun <T> targetColumn(targets: (T) -> List<PlayTarget>) = TableColumn<T, List<PlayTarget>>(tr("common.device")).apply {
    setCellValueFactory { javafx.beans.property.ReadOnlyObjectWrapper(targets(it.value)) }
    comparator = compareBy { deviceSummary(it) }
    prefWidth = 300.0
    minWidth = 210.0
    setCellFactory {
        object : TableCell<T, List<PlayTarget>>() {
            private val main = label("")
            private val sub = label("", "cell-detail")
            private val box = VBox(2.0, main, sub).apply { alignment = Pos.CENTER_LEFT }
            init { box.prefWidthProperty().bind(widthProperty().subtract(18)) }
            override fun updateItem(value: List<PlayTarget>?, empty: Boolean) {
                super.updateItem(value, empty)
                graphic = null
                tooltip = null
                if (empty || value == null) return
                main.text = deviceSummary(value)
                sub.text = value.map { it.languageSummary }.distinct().joinToString("  ·  ")
                sub.isManaged = value.isNotEmpty()
                sub.isVisible = sub.isManaged
                tooltip = Tooltip(value.joinToString("\n").ifEmpty { tr("shelf.noRecordedPlayDevice") })
                graphic = box
            }
        }
    }
}

private class CollectionFilter(val name: String?) {
    override fun toString() = name ?: tr("shelf.allCollections")
}

private class DeviceFilter(val id: String?, private val title: String) {
    override fun toString() = title
}

internal class LibraryScreen(private val app: ShelfApp) {
    private var releases = emptyList<Release>()
    private val icons = ShelfIcons(app.library, app.scope, app.dispatchers.io)
    private val table = TableView<Release>().apply {
        selectionModel.selectionMode = SelectionMode.MULTIPLE
        id = "shelf-releases"
        columns.setAll(icons.column(), column<Release>(tr("common.version"), 110.0) { (val code, val version) -> version.ifBlank { code.toString() } }.apply { minWidth = 80.0 },
            targetColumn { it.targets }, column<Release>(tr("common.size"), 93.0) { bytes(it.size) }.apply { minWidth = 78.0 })
        columnResizePolicy = TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN
        setRowFactory {
            TableRow<Release>().apply { setOnMouseClicked { if (it.clickCount == 2 && !isEmpty) details(item) } }
        }
    }
    // Keep the original column references even if the user drags them into a different order.
    private val headers = table.columns.toList()
    private var query = ""
    private var group: String? = null
    private var deviceId: String? = null

    private var advanced = ShelfFilters()

    fun refresh(all: List<Release>) {
        releases = all
        render()
    }

    fun showRelease(release: Release, all: List<Release>) {
        releases = all
        if (group != release.collection) group = null
        query = ""
        if (!advanced.matches(release, app.lastCheck, deviceId)) advanced = ShelfFilters()
        if (!release.matchesDevice(deviceId)) deviceId = null
        render()
        table.selectionModel.clearSelection()
        table.selectionModel.select(release)
        table.scrollTo(release)
    }

    fun received(release: Release) {
        val existing = releases.find { it.id == release.id }
        releases = if (existing == null) listOf(release) + releases else releases.map {
            if (it.id == release.id) release.copy(collection = it.collection, targets = (it.targets + release.targets).distinct()) else it
        }
        render()
    }

    fun show() {
        render()
        app.work(tr("shelf.openingYourShelf"), { app.library.all() }) { releases = it; render() }
    }

    private fun import(paths: List<Path>) = app.work(tr("shelf.readingAndroidManifests"), {
        val imported = app.library.importFiles(paths)
        imported.size to app.library.all()
    }) { [count, all] -> releases = all; render(); app.say(tr("shelf.imported", count)) }

    private fun choose() {
        val chooser = FileChooser().apply {
            title = tr("shelf.importAndroidPackages")
            val patterns = listOf("apk", "obb", "apkm", "apks", "xapk", "zip")
                .flatMap { listOf("*.$it", "*.${it.uppercase()}") }
            extensionFilters.add(FileChooser.ExtensionFilter(tr("shelf.androidPackagesAndExpansions"), patterns))
        }
        chooser.showOpenMultipleDialog(app.stage)?.let { import(it.map { f -> f.toPath() }) }
    }

    private fun render() {
        headers.zip(listOf(tr("common.application"), tr("common.version"), tr("common.device"), tr("common.size")))
            .forEach { [column, title] -> column.text = title }
        table.placeholder = emptyMessage(Glyph.SEARCH, tr("shelf.noMatchingReleases"), tr("shelf.tryADifferentSearchOr"))
        val panel = VBox(14.0)
        val collectionCount = releases.map { it.collection }.filter(String::isNotBlank).distinct().size
        if (releases.isNotEmpty()) {
            val totals = row(metric(tr("shelf.applications"), tr("common.number", releases.distinctBy { it.pkg }.size), Glyph.APPS),
                Separator(javafx.geometry.Orientation.VERTICAL),
                metric(tr("shelf.releases"), tr("common.number", releases.size), Glyph.LAYERS),
                Separator(javafx.geometry.Orientation.VERTICAL),
                metric(tr("common.storage"), bytes(releases.sumOf { it.size }), Glyph.STORAGE)
            ).apply { styleClass.add("shelf-summary") }
            panel.children.add(totals)
        }
        if (releases.isEmpty()) {
            val empty = VBox(10.0, picture("empty-shelf", 244.0), label(tr("shelf.yourShelfIsEmpty"), "section-title"),
                label(tr("shelf.dropApksAndAppBundles"), "muted"),
                action(tr("shelf.chooseFiles")) { choose() }.withIcon(Glyph.FOLDER)).apply {
                alignment = Pos.CENTER; styleClass.add("empty-state")
                maxHeight = Double.MAX_VALUE
            }
            VBox.setVgrow(empty, Priority.ALWAYS)
            panel.children.add(empty)
        } else {
            val filter = TextField(query).apply {
                id = "page-search"
                promptText = tr("shelf.searchShelf")
                minWidth = 100.0
                HBox.setHgrow(this, Priority.ALWAYS)
            }
            val filters = buildList {
                add(DeviceFilter(null, tr("shelf.allDevices")))
                releases.flatMap { it.targets }.distinctBy { it.deviceId }.sortedBy { it.deviceName.lowercase() }
                    .forEach { add(DeviceFilter(it.deviceId, it.deviceName)) }
                if (releases.any { it.targets.isEmpty() }) add(DeviceFilter("", tr("common.unknown")))
            }
            val currentFilter = filters.find { it.id == deviceId } ?: filters.first()
            deviceId = currentFilter.id
            val groups = object : ComboBox<CollectionFilter>() {
                // Keep the translated collection filter readable without letting long names crowd out search.
                override fun computeMinWidth(height: Double) = prefWidth(height).coerceIn(135.0, 170.0)
            }.apply {
                id = "shelf-collection-filter"
                maxWidth = 195.0
                items.add(CollectionFilter(null))
                items.addAll(releases.asSequence().map { it.collection }.filter(String::isNotBlank).distinct().sorted().map(::CollectionFilter)
                    .toList())
                value = items.find { it.name == group } ?: items.first()
                group = value.name
            }
            fun update() {
                table.items.setAll(releases.filter { advanced.accepts(it, app.lastCheck, deviceId, group, query) })
            }
            filter.textProperty().addListener { _, _, s -> query = s; update() }
            groups.setOnAction { group = groups.value?.name; update() }
            val devices = deviceDropdown("shelf-device-filter", currentFilter, filters) {
                deviceId = it.id
                text = it.toString()
                update()
            }.apply {
                accessibleText = tr("shelf.filterByDownloadDevice")
                prefWidth = 250.0
                minWidth = 175.0
                tooltip = Tooltip().also { it.textProperty().bind(textProperty()) }
            }
            update()
            val details = action(tr("common.details")) { table.selectionModel.selectedItem?.let(::details) }
            val versions = action(tr("common.versions")) {
                table.selectionModel.selectedItem?.let {
                    app.chooseVersion(App(packageName = it.pkg, displayName = it.title), it)
                }
            }
            val selected = table.selectionModel.selectedItems
            val export = MenuButton(tr("shelf.export")).apply {
                for (format in ExportFormat.entries) {
                    val item = MenuItem("${format.title}…")
                    item.visibleProperty().bind(Bindings.createBooleanBinding({ format.supportsAll(selected) }, selected))
                    item.setOnAction { export(selected.toList(), format) }
                    items.add(item)
                }
            }
            val share = action(tr("shelf.share")) { table.selectionModel.selectedItem?.let(::share) }
            val organize = action(tr("shelf.collection")) { categorize(selected.toList()) }
            val install = action(tr("shelf.install")) { install(selected.toList()) }
            val remove = action(tr("common.remove"), "danger") { remove(selected.toList()) }
            val notSingle = Bindings.size(selected).isNotEqualTo(1)
            for (button in listOf(details, share)) button.disableProperty().bind(notSingle)
            versions.disableProperty().bind(notSingle.or(app.restoring))
            for (button in listOf(export, organize, install, remove)) button.disableProperty().bind(Bindings.isEmpty(selected))
            VBox.setVgrow(table, Priority.ALWAYS)
            val actions = row(details, versions, export, share, organize, install, spacer(), remove, gap = 7.0)
            val icons = mapOf(details to Glyph.INFO, versions to Glyph.LAYERS, export to Glyph.EXPORT,
                share to Glyph.LINK, organize to Glyph.FOLDER, install to Glyph.PHONE, remove to Glyph.REMOVE)
            for ([button, symbol] in icons) {
                val glyph = symbol.node()
                button.graphicProperty().bind(Bindings.createObjectBinding({
                    glyph.takeIf { panel.width > 812 }
                }, panel.widthProperty()))
            }
            actions.styleClass.add("shelf-actions")
            val compact = javafx.css.PseudoClass.getPseudoClass("compact")
            val narrow = javafx.css.PseudoClass.getPseudoClass("narrow")
            actions.widthProperty().addListener { _, _, width ->
                actions.pseudoClassStateChanged(compact, width.toDouble() < 840.0)
                actions.pseudoClassStateChanged(narrow, width.toDouble() < 655.0)
            }
            val more = action(if (advanced.count == 0) tr("shelf.filters") else tr("filters.count", advanced.count)) {
                app.work(tr("shelf.readingShelfMetadata"), { app.library.indexedReleases() }) { indexed ->
                    app.chooseFilters(indexed, advanced)?.let { advanced = it }
                    refresh(indexed)
                }
            }.withIcon(Glyph.FILTER).apply {
                id = "advanced-filters"
                minWidth = Region.USE_PREF_SIZE
            }
            panel.children.addAll(row(searchBox(filter), devices, groups, more), table, actions)
        }
        panel.setOnDragOver { e -> if (e.dragboard.hasFiles()) e.acceptTransferModes(TransferMode.COPY); e.consume() }
        panel.setOnDragDropped { e ->
            val files = e.dragboard.files
            if (files.isNotEmpty()) import(files.map { it.toPath() })
            e.isDropCompleted = files.isNotEmpty(); e.consume()
        }
        app.page(0, tr("nav.shelf"), tr("shelf.subtitle", collectionCount),
            panel, action(tr("common.checkUpdates")) { app.checkUpdates() }.apply {
                graphic = Glyph.UPDATE.node()
                if (releases.isEmpty()) isDisable = true else disableProperty().bind(app.restoring)
            },
            action(tr("shelf.importApks"), "primary") { choose() }.withIcon(Glyph.PLUS))
    }

    private fun metric(name: String, value: String, symbol: Glyph) =
        row(StackPane(symbol.node()).apply { styleClass.add("metric-icon") },
            VBox(1.0, label(name, "detail-key"), label(value, "metric-value")), gap = 14.0).apply {
            HBox.setHgrow(this, Priority.ALWAYS)
            prefWidth = 160.0
            styleClass.add("metric")
        }

    private fun details(r: Release) = app.showDetails(r, icons)

    private fun install(releases: List<Release>) {
        if (releases.distinctBy { it.pkg }.size != releases.size) {
            app.alert(tr("shelf.chooseOneReleasePerApp"), tr("shelf.selectASingleVersionOf"))
            return
        }
        app.work(tr("shelf.findingConnectedDevices"), { app.devices.connected() }) { devices ->
            if (devices.isEmpty()) {
                app.alert(tr("shelf.noAuthorizedDevices"), tr("shelf.connectADeviceAndEnable"))
            } else {
                val device = ComboBox<String>().apply { items.setAll(devices); selectionModel.selectFirst(); maxWidth = Double.MAX_VALUE }
                val form = VBox(10.0, label(releases.singleOrNull()?.toString() ?: tr("shelf.appsSelected", releases.size), "muted"),
                    heading(tr("common.androidDevice"), Glyph.PHONE), device).apply { prefWidth = 420.0 }
                val answer = app.dialog<ButtonType>(tr("shelf.installApps"), form, listOf(ButtonType.CANCEL, ButtonType.OK))
                if (answer.showAndWait().orElse(null) == ButtonType.OK) javafx.application.Platform.runLater {
                    val serial = device.value
                    app.work(tr("shelf.startingInstallation"), {
                        for (release in releases) {
                            kotlinx.coroutines.currentCoroutineContext().ensureActive()
                            app.say(tr("common.installing", release.title))
                            app.devices.install(app.library, release, serial)
                        }
                    }) { app.say(tr("shelf.installed", releases.size, serial)) }
                }
            }
        }
    }

    private fun export(selected: List<Release>, format: ExportFormat) {
        val chooser = DirectoryChooser().apply {
            initialDirectory = app.settings.exports?.toFile()?.takeIf(File::isDirectory) ?: exportDirectory()
            title = if (format == ExportFormat.FOLDER) tr("shelf.chooseWhereToExportRelease")
                else tr("shelf.chooseWhereToSave", format.title)
        }
        val target = chooser.showDialog(app.stage)?.toPath() ?: return
        app.work(tr("shelf.exportingSelectedReleases"), {
            selected.map { release ->
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                app.library.export(release, target, format)
            }
        }) { paths ->
            app.say(paths.singleOrNull()?.let { tr("shelf.exportedTo", it) } ?: tr("shelf.exported", paths.size, target))
        }
    }
    private fun categorize(selected: List<Release>) {
        val field = TextField(selected.map { it.collection }.distinct().singleOrNull().orEmpty()).apply { promptText = tr("shelf.collectionName") }
        val form = VBox(10.0, label(tr("shelf.leaveTheNameBlankTo"), "muted"), field).apply { prefWidth = 390.0 }
        val save = ButtonType(tr("common.save"), ButtonBar.ButtonData.OK_DONE)
        val answer = app.dialog<ButtonType>(tr("shelf.setCollection"), form, listOf(ButtonType.CANCEL, save)).showAndWait()
        val name = field.text
        if (answer.orElse(null) == save) app.work(tr("shelf.savingCollection"), {
            selected.forEach { app.library.categorize(it, name) }
            app.library.all()
        }) { releases = it; render() }
    }
    private fun remove(selected: List<Release>) {
        val subject = selected.singleOrNull()?.toString() ?: tr("shelf.selected", selected.size)
        val remove = ButtonType(tr("common.remove"), ButtonBar.ButtonData.LEFT)
        val dialog = app.dialog<ButtonType>(tr("shelf.removeFromShelf"), VBox(12.0, label(subject, "group-title").apply { isWrapText = true },
            label(tr("shelf.thisDeletesTheArchivedFiles"), "muted")).apply { prefWidth = 390.0 }, listOf(ButtonType.CANCEL, remove))
        dialog.dialogPane.lookupButton(remove).styleClass.add("danger")
        if (dialog.showAndWait().orElse(null) == remove) app.work(tr("shelf.removingRelease"), {
            selected.forEach { app.library.remove(it) }
            app.library.all()
        }) { releases = it; render() }
    }
    private fun share(r: Release) {
        val addresses = Share.addresses()
        if (addresses.isEmpty()) { app.alert(tr("shelf.shareRelease"), tr("shelf.connectToALocalNetwork")); return }
        val address = if (addresses.size == 1) addresses.single() else {
            val box = ComboBox<Inet4Address>().apply { items.addAll(addresses); value = addresses.first() }
            if (app.dialog<ButtonType>(tr("shelf.chooseNetworkAddress"), box, listOf(ButtonType.CANCEL, ButtonType.OK))
                    .showAndWait().orElse(null) != ButtonType.OK) return
            box.value
        }
        try {
            Share.start(app.library, r, address).use { share ->
                val png = qrPng(share.url)
                val qr = ImageView(Image(png.inputStream())).apply { fitWidth = 216.0; isPreserveRatio = true; isSmooth = false }
            qr.nodeOrientation = javafx.geometry.NodeOrientation.LEFT_TO_RIGHT
            val url = TextField(share.url).apply {
                nodeOrientation = javafx.geometry.NodeOrientation.LEFT_TO_RIGHT
                isEditable = false
                prefColumnCount = 34
            }
                val copy = action(tr("shelf.copyLink")) { Clipboard.getSystemClipboard().setContent(ClipboardContent().apply { putString(share.url) }) }
                val save = action(tr("shelf.saveQr")) {
                    FileChooser().apply { initialFileName = "apk-shelf-qr.png" }.showSaveDialog(app.stage)?.writeBytes(png)
                }
                val panel = VBox(14.0, qr, label(tr("shelf.scanOnTheSameNetwork"), "muted"),
                    row(url.apply { HBox.setHgrow(this, Priority.ALWAYS) }, copy.withIcon(Glyph.LINK)), save).apply { alignment = Pos.CENTER }
                app.dialog<ButtonType>(tr("shelf.shareTitle", r.title), panel).showAndWait()
            }
        } catch (e: Exception) { app.alert(tr("shelf.sharingFailed"), e.message.orEmpty()) }
    }
}
