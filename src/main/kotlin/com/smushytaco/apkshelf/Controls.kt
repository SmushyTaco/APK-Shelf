package com.smushytaco.apkshelf

import javafx.geometry.Pos
import javafx.scene.Node
import javafx.scene.control.Labeled
import javafx.scene.control.ScrollPane
import javafx.scene.control.TextField
import javafx.scene.layout.*
import javafx.scene.shape.SVGPath

// Shared 20-unit outline icons. Paint and interaction states live in shelf.css.
internal enum class Glyph(val path: String) {
    SHELF("M2 17h16M3 14V3h3v11zM9 14V3M12 4l3-1 3 10-3 1z"),
    PLAY("M3 2v16l15-8zM4 3l10 9M4 17l10-9"),
    PHONE("M6 1.5h8q2 0 2 2v13q0 2-2 2H6q-2 0-2-2v-13q0-2 2-2zM9 15.5h2"),
    DOWNLOAD("M10 2v11m-4-4 4 4 4-4M2 13v3q0 2 2 2h12q2 0 2-2v-3"),
    SEARCH("M14 8.5a6 6 0 1 1-12 0 6 6 0 1 1 12 0M12.5 13l5 5"),
    PLUS("M3 10h14M10 3v14"),
    UPDATE("M17 8a7 7 0 0 0-12-3L3 7m0-5v5h5M3 12a7 7 0 0 0 12 3l2-2m0 5v-5h-5"),
    APPS("M2 2h6v6H2zM12 2h6v6h-6zM2 12h6v6H2zM12 12h6v6h-6z"),
    LAYERS("M1.5 6l8.5-4.5L18.5 6 10 10.5zM2 10l8 4 8-4M2 14l8 4 8-4"),
    STORAGE("M2 11l2.5-8h11l2.5 8v6H2zM2 11h16M5 14h1m3 0h1"),
    FOLDER("M2 16V4h6l2 2h8v10zM2 9h16"),
    PERSON("M13.5 6a3.5 3.5 0 1 1-7 0 3.5 3.5 0 1 1 7 0M3 18q0-6 7-6t7 6"),
    LINK("M8 12l4-4M7 8l-3 3a4 4 0 0 0 5.7 5.7l3-3M13 12l3-3a4 4 0 0 0-5.7-5.7l-3 3"),
    CAMERA("M2 6h4l1.5-3h5L14 6h4v11H2zM13 11a3 3 0 1 1-6 0 3 3 0 1 1 6 0"),
    CHECK("M2 10l5 5L18 4"),
    SETTINGS("M2 5h3m4 0h9M2 15h9m4 0h3M9 5a2 2 0 1 1-4 0 2 2 0 1 1 4 0M15 15a2 2 0 1 1-4 0 2 2 0 1 1 4 0"),
    FILTER("M2 3h16l-6 7v6l-4 2v-8Z"),
    GLOBE("M18 10a8 8 0 1 1-16 0 8 8 0 1 1 16 0M2 10h16M10 2q-6 8 0 16 6-8 0-16"),
    REMOVE("M2 5h16M7 5V2h6v3M4 5l1 13h10l1-13M8 8v7m4-7v7"),
    INFO("M18 10a8 8 0 1 1-16 0 8 8 0 1 1 16 0M10 9v5M10 6v.4"),
    EXPORT("M10 13V2m-4 4 4-4 4 4M2 11v6h16v-6");

    fun node() = SVGPath().also {
        it.content = path
        it.styleClass.add("line-icon")
        if (this == PLAY) it.nodeOrientation = javafx.geometry.NodeOrientation.LEFT_TO_RIGHT
    }
}

internal fun <T : Labeled> T.withIcon(symbol: Glyph): T = apply { graphic = symbol.node() }

internal fun card(vararg items: Node, gap: Double = 12.0) = VBox(gap, *items).apply {
    styleClass.add("form-card")
}

internal fun heading(title: String, symbol: Glyph) = label(title, "group-title").withIcon(symbol)

internal fun searchBox(field: TextField): StackPane {
    field.styleClass.add("search-input")
    val glass = Glyph.SEARCH.node().apply { isMouseTransparent = true }
    StackPane.setMargin(glass, javafx.geometry.Insets(0.0, 0.0, 0.0, 12.0))
    return StackPane(field, glass).apply {
        alignment = Pos.CENTER_LEFT
        HBox.setHgrow(this, Priority.ALWAYS)
        minWidth = 112.0
    }
}

internal fun emptyMessage(symbol: Glyph, title: String, hint: String) = VBox(9.0,
    StackPane(symbol.node()).apply { styleClass.add("empty-symbol") },
    label(title, "section-title"), label(hint, "muted").apply { isWrapText = true }
).apply { alignment = Pos.CENTER }

internal fun scrollPage(body: Region) = ScrollPane(body).apply {
    styleClass.add("clean-scroll")
    isFitToWidth = true
    hbarPolicy = ScrollPane.ScrollBarPolicy.NEVER
    minHeight = 0.0
}
