package com.smushytaco.apkshelf

import javafx.scene.control.ButtonType
import javafx.scene.control.ComboBox
import javafx.scene.control.TextField
import javafx.scene.layout.HBox
import javafx.scene.layout.Priority
import javafx.scene.layout.VBox
import javafx.stage.FileChooser

internal class DeviceScreen(private val app: ShelfApp) {
    private val serials = ComboBox<String>().apply { maxWidth = Double.MAX_VALUE }
    private val releases = ComboBox<Release>().apply { maxWidth = Double.MAX_VALUE }

    fun show() {
        serials.promptText = tr("devices.chooseADevice")
        releases.promptText = tr("devices.chooseAnArchivedRelease")
        val install = action(tr("devices.installOnDevice"), "primary") {
            val release = releases.value
            val serial = serials.value
            app.work(tr("common.installing", release.title), { app.devices.install(app.library, release, serial) }) {
                app.say(tr("devices.installed", release.title, serial))
            }
        }
        install.disableProperty().bind(serials.valueProperty().isNull.or(releases.valueProperty().isNull))
        val screenshot = action(tr("devices.saveScreenshot")) {
            val target = FileChooser().apply { initialFileName = "device-screenshot.png" }.showSaveDialog(app.stage)
            val serial = serials.value
            if (target != null) app.work(tr("devices.capturingScreenshot"), { app.devices.screenshot(serial, target.toPath()) }) {
                app.say(tr("common.saved", target.name))
            }
        }
        screenshot.disableProperty().bind(serials.valueProperty().isNull)
        serials.minWidth = 130.0
        releases.minWidth = 130.0
        HBox.setHgrow(serials, Priority.ALWAYS)
        HBox.setHgrow(releases, Priority.ALWAYS)
        val status = label("", "muted")
        fun describe() {
            status.text = tr("devices.available", serials.items.size)
        }
        describe()
        val device = card(row(heading(tr("common.androidDevice"), Glyph.PHONE), spacer(), status),
            label(tr("devices.enableUsbDebuggingAuthorizeThis"), "muted").apply { isWrapText = true },
            row(serials, screenshot.withIcon(Glyph.CAMERA)))
        val target = label("", "muted").apply {
            isWrapText = true
            textProperty().bind(javafx.beans.binding.Bindings.createStringBinding({
                releases.value?.let { "${bytes(it.size)}  ·  ${it.targetSummary}" } ?: tr("devices.selectAnAppFromMy")
            }, releases.valueProperty()))
        }
        val form = card(heading(tr("devices.installFromShelf"), Glyph.SHELF), target, row(releases, install))
        val link = TextField().apply {
            nodeOrientation = javafx.geometry.NodeOrientation.LEFT_TO_RIGHT
            promptText = "https://"
            HBox.setHgrow(this, Priority.ALWAYS)
        }
        val open = action(tr("devices.openOnDevice")) {
            val serial = serials.value
            val url = link.text.trim()
            app.work(tr("devices.openingLinkOnDevice"), { app.devices.openUrl(serial, url) }) { app.say(tr("devices.sentLinkTo", serial)) }
        }
        open.disableProperty().bind(serials.valueProperty().isNull.or(link.textProperty().isEmpty))
        val qr = action(tr("devices.showQr")) {
            try {
                val png = qrPng(link.text.trim())
                val image = javafx.scene.image.ImageView(javafx.scene.image.Image(png.inputStream()))
                image.nodeOrientation = javafx.geometry.NodeOrientation.LEFT_TO_RIGHT
                image.fitWidth = 230.0; image.isPreserveRatio = true; image.isSmooth = false
                val save = action(tr("devices.saveImage")) {
                    FileChooser().apply { initialFileName = "apk-shelf-qr.png" }.showSaveDialog(app.stage)?.writeBytes(png)
                }
                app.dialog<ButtonType>(tr("devices.qrCode"), VBox(12.0, image, save).apply { alignment = javafx.geometry.Pos.CENTER }).showAndWait()
            } catch (e: Exception) { app.alert(tr("devices.qrCodeUnavailable"), e.message.orEmpty()) }
        }
        qr.disableProperty().bind(link.textProperty().isEmpty)
        val links = card(heading(tr("devices.sendALink"), Glyph.LINK), row(link, open, qr))
        val panel = scrollPage(VBox(14.0, device, form, links))
        app.page(2, tr("nav.devices"), tr("devices.installArchivedAppsOverAndroid"), panel,
            action(tr("devices.findDevices"), "primary") {
                app.work(tr("devices.findingAuthorizedDevices"), { app.devices.connected() to app.library.all() }) { [ids, apps] ->
                    serials.items.setAll(ids); releases.items.setAll(apps)
                    serials.selectionModel.selectFirst(); releases.selectionModel.selectFirst()
                    describe()
                    app.say(tr("devices.found", ids.size))
                }
            }.withIcon(Glyph.UPDATE))
    }
}
