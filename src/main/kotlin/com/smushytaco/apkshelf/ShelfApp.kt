@file:Suppress("kotlin:S1192")

package com.smushytaco.apkshelf

import com.smushytaco.apkshelf.platform.VaultUnavailable
import javafx.application.Application
import javafx.application.Platform
import javafx.geometry.Insets
import javafx.geometry.Pos
import javafx.scene.Node
import javafx.scene.Scene
import javafx.scene.control.*
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyCodeCombination
import javafx.scene.input.KeyCombination.SHORTCUT_DOWN
import javafx.scene.layout.*
import javafx.scene.shape.SVGPath
import javafx.stage.Stage
import kotlinx.coroutines.*
import kotlinx.coroutines.javafx.JavaFx
import kotlin.time.Duration.Companion.milliseconds


internal const val assets = "/com/smushytaco/apkshelf/"
internal fun label(text: String, style: String = "") = Label(text).apply { if (style.isNotEmpty()) styleClass.add(style) }
internal fun action(text: String, style: String = "", block: () -> Unit) = Button(text).apply {
    if (style.isNotEmpty()) styleClass.add(style)
    setOnAction { block() }
}
internal fun row(vararg nodes: Node, gap: Double = 10.0) = HBox(gap, *nodes).apply { alignment = Pos.CENTER_LEFT }
internal fun spacer() = Region().apply { HBox.setHgrow(this, Priority.ALWAYS) }
internal fun icon(path: String) = SVGPath().apply {
    content = path
    styleClass.add("icon")
}
internal fun <T> ShelfApp.dialog(titleText: String, content: Node, buttons: List<ButtonType> = listOf(ButtonType.CLOSE)): Dialog<T> =
    Dialog<T>().apply {
        initOwner(stage); title = titleText
        I18n.applyLayout(dialogPane)
        dialogPane.headerText = titleText
        dialogPane.content = content
        dialogPane.buttonTypes.setAll(buttons)
        dialogPane.stylesheets.add(stylesheet)
        for (type in buttons) {
            val button = dialogPane.lookupButton(type)
            when (type) {
                ButtonType.OK -> (button as Button).text = tr("common.ok")
                ButtonType.CANCEL -> (button as Button).text = tr("common.cancel")
                ButtonType.CLOSE -> (button as Button).text = tr("common.close")
            }
            ButtonBar.setButtonUniformSize(button, false)
            if (type.buttonData == ButtonBar.ButtonData.OK_DONE) button.styleClass.add("primary")
        }
    }

class ShelfApp internal constructor(
    internal val dispatchers: AppDispatchers,
    internal val uiDispatcher: CoroutineDispatcher = Dispatchers.JavaFx
) : Application() {
    // The JavaFX launcher constructs the application by reflection.
    constructor() : this(AppDispatchers())

    internal lateinit var stage: Stage
    internal var settings = Settings.load()
    private var openFolder = settings.shelf ?: Settings.home
    internal val library by lazy { Library(openFolder) }
    internal val restoring = javafx.beans.property.SimpleBooleanProperty(false)
    init { I18n.select(settings.displayLanguage) }
    private var signInMessage: () -> String = { "" }
    private fun signInLabel(message: () -> String) {
        signInMessage = message
        signInStatus.text = message()
    }
    private val signInStatus = label("", "muted")
    internal var lastCheck: LastCheck? = null
        private set
    internal fun onUpdateReport(report: UpdateReport, all: List<Release>) {
        lastCheck = LastCheck(play, report)
        catalog.refresh(all)
    }
    internal var play = PlayStore()
        set(value) {
            field = value
            lastCheck = null
            signInLabel { "" }
        }
    internal val devices get() = Devices(settings.adb)
    internal val stylesheet = requireNotNull(javaClass.getResource(assets + "shelf.css")).toExternalForm()
    internal val scope = CoroutineScope(SupervisorJob() + uiDispatcher)
    private val body = BorderPane()
    private val status = label(tr("app.ready"), "muted")
    private val cancel = action(tr("common.cancel"), "quiet") { job?.cancel() }
    private var job: Job? = null
    private val buttons = mutableListOf<Button>()
    private val catalog by lazy { LibraryScreen(this) }
    private val store by lazy { PlayScreen(this) }
    internal val downloads by lazy { Downloads(this, scope) }
    internal fun showRelease(release: Release, all: List<Release>) = catalog.showRelease(release, all)
    private var activePage = 0

    internal fun browsePlay() = store.show()

    private var transferTotal = 0
    private val workspace = label("", "eyebrow")
    internal fun applyLanguage() {
        I18n.select(settings.displayLanguage)
        stage.scene.nodeOrientation = I18n.orientation
        I18n.applyLayout(stage.scene.root)
        workspace.text = tr("nav.workspace")
        cancel.text = tr("common.cancel")
        signInStatus.text = signInMessage()
        buttons[0].text = tr("nav.shelf")
        buttons[1].text = tr("nav.play")
        buttons[2].text = tr("nav.devices")
        transferCount(transferTotal)
        buttons[4].text = tr("nav.settings")
    }

    internal fun transferCount(count: Int) {
        transferTotal = count
        buttons[3].text = if (count == 0) tr("nav.downloads") else tr("nav.downloadCount", count)
    }

    internal fun releaseAdded(release: Release) {
        if (activePage == 0 && !body.isDisable) catalog.received(release)
        if (!body.isDisable) say(tr("app.addedToShelf", release.title))
    }

    private val hardware by lazy { DeviceScreen(this) }

    override fun start(primaryStage: Stage) {
        stage = primaryStage
        val brand = row(picture("mark", 34.0), label("APK Shelf", "brand")).apply { styleClass.add("brand-row") }
        workspace.text = tr("nav.workspace")
        VBox.setMargin(workspace, Insets(32.0, 0.0, 6.0, 12.0))
        val sidebar = VBox(6.0, brand, workspace)
        sidebar.styleClass.add("sidebar")
        listOf(
            Triple(tr("nav.shelf"), Glyph.SHELF) { catalog.show() },
            Triple(tr("nav.play"), Glyph.PLAY) { store.show() },
            Triple(tr("nav.devices"), Glyph.PHONE) { hardware.show() },
            Triple(tr("nav.downloads"), Glyph.DOWNLOAD) { downloads.show() },
            Triple(tr("nav.settings"), Glyph.SETTINGS) { showSettings() }
        ).forEach { [name, symbol, navigate] ->
            val button = action(name, "nav") { navigate() }.withIcon(symbol).apply {
                maxWidth = Double.MAX_VALUE
            }
            buttons.add(button); sidebar.children.add(button)
        }
        val bottomSpace = Region().also { VBox.setVgrow(it, Priority.ALWAYS) }
        sidebar.children.addAll(bottomSpace, label("APK Shelf   ·   v1.0", "sidebar-footer"))
        body.left = sidebar
        cancel.isVisible = false; cancel.managedProperty().bind(cancel.visibleProperty())
        val footer = row(label("●", "status-light"), status, spacer(), signInStatus, cancel).apply { styleClass.add("status-bar") }
        val root = BorderPane(body).apply { bottom = footer }
        val scene = Scene(root, 1080.0, 720.0).apply { nodeOrientation = I18n.orientation }
        I18n.applyLayout(root)
        scene.stylesheets.add(stylesheet)
        // JavaFX maps SHORTCUT_DOWN to Command on macOS and Ctrl elsewhere.
        fun shortcut(code: KeyCode, run: () -> Unit) {
            scene.accelerators[KeyCodeCombination(code, SHORTCUT_DOWN)] = Runnable {
                if (!body.isDisabled) run()
            }
        }
        listOf(KeyCode.DIGIT1, KeyCode.DIGIT2, KeyCode.DIGIT3, KeyCode.DIGIT4, KeyCode.DIGIT5)
            .forEachIndexed { i, key -> shortcut(key) { buttons[i].fire() } }
        shortcut(KeyCode.COMMA) { buttons.last().fire() }
        shortcut(KeyCode.F) {
            (body.center?.lookup("#page-search") as? TextField)?.apply { requestFocus(); selectAll() }
        }
        stage.title = "APK Shelf"
        stage.icons.addAll(iconSizes.map(::windowMark))
        stage.minWidth = 880.0; stage.minHeight = 610.0
        stage.scene = scene
        stage.show()
        body.requestFocus()
        buttons[1].disableProperty().bind(restoring)
        try {
            if (settings.shelf != null) check(java.nio.file.Files.isDirectory(openFolder))
            library // Verify that this folder can be opened before restoring a profile.
        } catch (_: Exception) {
            val message = label(tr("app.apkShelfCouldntOpen", openFolder), "dialog-message")
                .apply { isWrapText = true; prefWidth = 440.0 }
            val fallback = ButtonType(tr("app.openDefaultLibrary"), ButtonBar.ButtonData.OK_DONE)
            val choices = if (openFolder == Settings.home) listOf(ButtonType.CLOSE) else listOf(ButtonType.CANCEL, fallback)
            if (dialog<ButtonType>(tr("app.libraryUnavailable"), message, choices).showAndWait().orElse(null) != fallback) {
                stage.close()
                return
            }
            openFolder = Settings.home
            settings = settings.copy(shelf = null)
            catalog.show()
            alert(tr("app.usingTheDefaultLibrary"), tr("app.automaticSignInWasSkipped"))
            return
        }
        restoreAtStartup()
        System.getenv("APK_SHELF_GUI_QUEUE")?.takeIf { it.isNotBlank() }?.let { downloads.listen(it) }
        catalog.show()
    }

    private fun restoreAtStartup() {
        restoring.set(true)
        scope.launch {
            try {
                val profiles = Profiles(library.root)
                val name = withContext(dispatchers.io) { profiles.startupName() } ?: return@launch
                signInLabel { tr("app.signingInToGooglePlay") }
                val store = withTimeoutOrNull(25_000.milliseconds) {
                    withContext(dispatchers.io) {
                        if (!profiles.systemAvailable()) throw VaultUnavailable()
                        profiles.open(name)
                    }
                }
                if (store == null) signInLabel { tr("app.signInTimedOutGuest") }
                else {
                    play = store
                    signInLabel { tr("app.signedIn", name) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: VaultUnavailable) {
                signInLabel { tr("profiles.vaultUnavailable") }
            } catch (_: Exception) {
                signInLabel { tr("app.guestSessionSignInFailed") }
            } finally {
                restoring.set(false)
            }
        }
    }

    internal fun page(index: Int, title: String, subtitle: String, content: Node, vararg tools: Node) {
        activePage = index
        buttons.forEachIndexed { i, btn -> btn.pseudoClassStateChanged(javafx.css.PseudoClass.getPseudoClass("active"), i == index) }
        val subtitleLabel = label(subtitle, "muted").apply { tooltip = Tooltip(subtitle) }
        val titles = VBox(4.0, label(title, "page-title"), subtitleLabel).apply {
            minWidth = 0.0
            HBox.setHgrow(this, Priority.ALWAYS)
        }
        val header = row(titles, *tools)
        val panel = VBox(22.0, header, content).apply { styleClass.add("workspace") }
        VBox.setVgrow(content, Priority.ALWAYS)
        body.center = panel
    }

    internal fun say(message: String) { if (Platform.isFxApplicationThread()) status.text = message else Platform.runLater { status.text = message } }
    internal fun <T> work(message: String, task: suspend () -> T, done: (T) -> Unit = {}) {
        if (job?.isActive == true) return
        say(message); body.isDisable = true; cancel.isVisible = true
        job = scope.launch {
            try {
                @Suppress("kotlin:S6311")
                val result = withContext(dispatchers.io) { task() }
                say(tr("app.ready"))
                done(result)
            } catch (_: CancellationException) { say(tr("common.cancelled")) }
            catch (e: Exception) {
                val detail = e.localizedMessage?.take(400) ?: e.javaClass.simpleName
                say(tr("app.actionFailed"))
                alert(tr("app.couldntFinishThisAction"), detail)
            } finally {
                body.isDisable = false; cancel.isVisible = false
            }
        }
    }
    internal fun alert(title: String, message: String) {
        dialog<ButtonType>(title, label(message, "dialog-message").apply { isWrapText = true; prefWidth = 400.0; maxWidth = 460.0 }).showAndWait()
    }
    override fun stop() { scope.cancel() }
}
