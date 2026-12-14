package com.smushytaco.apkshelf

import javafx.application.Platform
import javafx.geometry.Pos
import javafx.scene.control.*
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyEvent
import javafx.scene.layout.VBox
import javafx.stage.Popup
import javafx.stage.Screen

// Filtering only changes the popup list. Commit a choice on click or Enter.
internal fun <T : Any> searchDropdown(
    controlId: String, caption: String, kind: String, prompt: String,
    matches: (String) -> List<T>, choose: Button.(T) -> Unit
): Button = Button().apply {
    id = controlId
    accessibleText = caption
    styleClass.add("search-choice")
    alignment = Pos.CENTER_LEFT
    maxWidth = Double.MAX_VALUE
    val button = this
    graphic = row(label("").apply { textProperty().bind(button.textProperty()) }, spacer(), icon("M0 0h9L4.5 5z")).apply {
        prefWidthProperty().bind(button.widthProperty().subtract(30))
    }
    contentDisplay = ContentDisplay.GRAPHIC_ONLY
    var activePopup: Popup? = null
    setOnAction {
        // JavaFX excludes the owner button from outside-click dismissal.
        activePopup?.let {
            it.hide()
            return@setOnAction
        }
        val owner = this
        val popup = Popup().apply {
            isAutoHide = true
            isHideOnEscape = true
            setOnHidden { activePopup = null }
        }
        val search = TextField().apply {
            id = "$kind-search"
            promptText = prompt
            accessibleText = promptText
        }
        val options = ListView<T>().apply {
            id = "$kind-options"
            placeholder = label(tr("common.noMatches"), "muted")
            fixedCellSize = 34.0
        }
        fun filter(text: String) {
            options.items.setAll(matches(text))
            options.prefHeight = options.items.size.coerceIn(1, 7) * options.fixedCellSize + 2
            if (popup.isShowing) popup.sizeToScene()
            if (options.items.isEmpty()) return
            val index = if (text.isBlank()) options.items.indexOfFirst { it.toString() == owner.text }.coerceAtLeast(0) else 0
            options.selectionModel.select(index)
            options.scrollTo((index - 2).coerceAtLeast(0))
        }
        fun select(option: T?) {
            if (option == null) return
            popup.hide()
            owner.requestFocus()
            choose(owner, option)
        }
        options.setCellFactory {
            object : ListCell<T>() {
                init { setOnMouseClicked { if (!isEmpty && it.button == javafx.scene.input.MouseButton.PRIMARY) select(item) } }
                override fun updateItem(value: T?, empty: Boolean) {
                    super.updateItem(value, empty)
                    text = if (empty) null else value?.toString()
                }
            }
        }
        search.textProperty().addListener { _, _, text -> filter(text) }
        search.addEventFilter(KeyEvent.KEY_PRESSED) { event ->
            when (event.code) {
                KeyCode.DOWN, KeyCode.UP -> {
                    if (event.code == KeyCode.DOWN) options.selectionModel.selectNext() else options.selectionModel.selectPrevious()
                    options.scrollTo(options.selectionModel.selectedIndex)
                    event.consume()
                }
                KeyCode.ENTER -> { select(options.selectionModel.selectedItem); event.consume() }
                else -> Unit
            }
        }
        options.setOnKeyPressed { if (it.code == KeyCode.ENTER) select(options.selectionModel.selectedItem) }
        filter("")
        val box = VBox(6.0, search, options).apply {
            I18n.applyLayout(this)
            styleClass.add("search-popup")
            stylesheets.add(requireNotNull(ShelfApp::class.java.getResource(assets + "shelf.css")).toExternalForm())
            prefWidth = owner.width.coerceAtLeast(390.0)
        }
        popup.content.add(box)
        val bounds = owner.localToScreen(owner.boundsInLocal)
        val screen = Screen.getScreensForRectangle(bounds.minX, bounds.minY, bounds.width, bounds.height)
            .firstOrNull()?.visualBounds ?: Screen.getPrimary().visualBounds
        val height = options.prefHeight + 72
        val y = if (screen.maxY - bounds.maxY >= height || bounds.minY - screen.minY < height) bounds.maxY + 4 else bounds.minY - height
        activePopup = popup
        popup.show(owner, bounds.minX, y)
        Platform.runLater { if (popup.isShowing) search.requestFocus() }
    }
}
