package com.smushytaco.apkshelf

import com.smushytaco.apkshelf.platform.DesktopPlatform
import com.smushytaco.apkshelf.platform.PlatformDirectories
import javafx.scene.control.ButtonType
import javafx.scene.control.ComboBox
import javafx.scene.control.TextField
import javafx.scene.control.Tooltip
import javafx.scene.layout.HBox
import javafx.scene.layout.Priority
import javafx.scene.layout.VBox
import javafx.stage.DirectoryChooser
import javafx.stage.FileChooser
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.*
import kotlin.io.path.*

internal data class Settings(
    val shelf: Path? = null, val exports: Path? = null,
    val simultaneous: Int = 2, val adb: Path? = null, val displayLanguage: String? = null
) {
    companion object {
        val home: Path get() = PlatformDirectories().data

        fun load(base: Path = home): Settings {
            val file = base.resolve("settings.properties")
            if (!file.isRegularFile()) return Settings()
            val values = Properties()
            file.inputStream().use { values.load(it) }
            fun path(key: String) = values.getProperty(key)?.let { runCatching { Path.of(it) }.getOrNull() }?.takeIf { it.isAbsolute }
            return Settings(path("shelf"), path("exports"),
                values.getProperty("simultaneous")?.toIntOrNull()?.takeIf { it in 1..8 } ?: 2, path("adb")?.takeIf { it.name.equals(DesktopPlatform.current.adbName, ignoreCase = DesktopPlatform.current == DesktopPlatform.WINDOWS) }, values.getProperty("displayLanguage")?.takeIf { it.isNotBlank() })
        }
    }

    fun save(base: Path = home) {
        require(simultaneous in 1..8)
        for (folder in listOfNotNull(shelf, exports)) {
            require(folder.isAbsolute && folder.isDirectory() && folder.isWritable()) {
                tr("settings.chooseAWritableFolderCannot", folder)
            }
        }
        require(adb == null || PlatformDirectories().validAdb(adb)) {
            tr("settings.selectAdbExeFromAndroid", DesktopPlatform.current.adbName)
        }
        val data = Properties().apply {
            shelf?.let { setProperty("shelf", it.toString()) }
            exports?.let { setProperty("exports", it.toString()) }
            setProperty("simultaneous", simultaneous.toString())
            displayLanguage?.let { setProperty("displayLanguage", it) }
            adb?.let { setProperty("adb", it.toString()) }
        }
        val temp = Files.createTempFile(base.createDirectories(), "settings-", ".tmp")
        try {
            temp.outputStream().use { data.store(it, "APK Shelf") }
            Files.move(temp, base.resolve("settings.properties"), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { temp.deleteIfExists() }
    }
}

internal fun validateShelf(target: Path, current: Path) {
    require(target.isDirectory() && target.isWritable()) { tr("settings.chooseAWritableLibraryFolder") }
    val old = if (current.isDirectory()) current.toRealPath() else current.toAbsolutePath().normalize()
    require(!target.toRealPath().startsWith(old.resolve("packages"))) { tr("settings.chooseAFolderOutsideThe") }
    Library(target).all()
}

internal fun ShelfApp.showSettings() {
    fun pathField(value: Path?, default: String, name: String) = TextField(value?.toString().orEmpty()).apply {
        nodeOrientation = javafx.geometry.NodeOrientation.LEFT_TO_RIGHT
        isEditable = false
        promptText = default
        accessibleText = name
        minWidth = 80.0
        HBox.setHgrow(this, Priority.ALWAYS)
        tooltip = Tooltip().also { tip ->
            tip.textProperty().bind(javafx.beans.binding.Bindings.createStringBinding({
                text.ifBlank { default }
            }, textProperty()))
        }
    }
    val location = pathField(settings.shelf, Settings.home.toString(), tr("settings.libraryFolder"))
    val exports = pathField(settings.exports, exportDirectory()?.toString() ?: tr("nav.downloads"), tr("settings.exportFolder"))
    val adb = pathField(settings.adb, tr("settings.detectFromAndroidSdkOr"), tr("settings.adbExecutable"))
    fun TextField.path() = text.takeIf(String::isNotEmpty)?.let { Path.of(it).toAbsolutePath().normalize() }
    fun picker(field: TextField) = row(field, action(tr("settings.browse")) {
        val choice = if (field === adb) FileChooser().apply {
            title = tr("settings.chooseAdbExe", DesktopPlatform.current.adbName)
            // The macOS open panel filters by extension. Unix adb has no extension.
            if (DesktopPlatform.current == DesktopPlatform.WINDOWS) {
                extensionFilters.add(FileChooser.ExtensionFilter(tr("settings.androidDebugBridge"), "*.exe"))
            }
            initialDirectory = field.path()?.parent?.toFile()?.takeIf(File::isDirectory)
        }.showOpenDialog(stage) else DirectoryChooser().apply {
            title = field.accessibleText
            initialDirectory = File(field.text.ifBlank { field.promptText }).takeIf(File::isDirectory)
        }.showDialog(stage)
        if (choice != null) field.text = choice.absolutePath
    }, action(tr("settings.reset"), "quiet") { field.clear() }.apply { accessibleText = tr("settings.resetField", field.accessibleText) })
    val limit = ComboBox<Int>().apply {
        id = "download-limit"
        items.setAll((1..8).toList())
        value = settings.simultaneous
        prefWidth = 90.0
    }
    val choices = (listOf(null) + I18n.supported).map(::DisplayLanguage)
    var selected = choices.find { it.tag == settings.displayLanguage } ?: choices.first()
    val language = searchDropdown("display-language", tr("settings.displayLanguage"), "display-language",
        tr("settings.searchLanguages"), { query -> choices.filter { it.matches(query) } }
    ) { selected = it; text = it.toString() }.apply { text = selected.toString() }
    val appearance = card(heading(tr("settings.displayLanguage"), Glyph.GLOBE), language,
        label(tr("settings.languageHint"), "muted").apply { isWrapText = true })
    val folders = card(heading(tr("common.storage"), Glyph.FOLDER), label(tr("settings.libraryFolder")), picker(location),
        label(tr("settings.switchesLibrariesAndSavedProfiles"), "muted").apply { isWrapText = true },
        label(tr("settings.defaultFolderForExportsAnd")), picker(exports))
    val transfers = card(row(heading(tr("settings.simultaneousDownloads"), Glyph.DOWNLOAD), spacer(), limit),
        label(tr("settings.loweringTheLimitLetsCurrent"), "muted").apply { isWrapText = true })
    val tools = card(heading(tr("settings.androidDebugBridge"), Glyph.PHONE), picker(adb))
    val save = action(tr("settings.saveSettings"), "primary") {
        val updated = Settings(location.path(), exports.path(), limit.value, adb.path(), selected.tag)
        val target = updated.shelf ?: Settings.home
        val restart = target != library.root
        if (restart && updated.shelf != settings.shelf) {
            val body = label(tr("settings.afterRestartApkShelfWill", target, library.root), "dialog-message")
                .apply { isWrapText = true; prefWidth = 450.0 }
            if (dialog<ButtonType>(tr("settings.switchLibraryOnRestart"), body, listOf(ButtonType.CANCEL, ButtonType.OK))
                    .showAndWait().orElse(null) != ButtonType.OK) return@action
        }
        work(tr("settings.savingSettings"), {
            if (restart) validateShelf(target, library.root)
            updated.save()
        }) {
            settings = updated
            downloads.setLimit(updated.simultaneous)
            applyLanguage()
            showSettings()
            say(if (restart) tr("settings.savedSettingsRestartToSwitch") else tr("settings.settingsSaved"))
        }
    }
    val subtitle = if ((settings.shelf ?: Settings.home) == library.root) tr("settings.storageTransfersAndAndroidTools")
        else tr("settings.restartApkShelfToSwitch")
    page(4, tr("nav.settings"), subtitle, scrollPage(VBox(14.0, appearance, folders, transfers, tools)), save)
}
