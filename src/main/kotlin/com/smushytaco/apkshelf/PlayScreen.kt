@file:Suppress("kotlin:S1192")

package com.smushytaco.apkshelf

import com.aurora.gplayapi.model.App
import com.aurora.gplayapi.session.TokenType
import javafx.application.Platform
import javafx.geometry.Pos
import javafx.scene.control.*
import javafx.scene.image.Image
import javafx.scene.image.ImageView
import javafx.scene.layout.HBox
import javafx.scene.layout.Priority
import javafx.scene.layout.Region
import javafx.scene.layout.VBox
import javafx.stage.FileChooser

internal fun App.plainDescription() = description.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
    .replace(Regex("<[^>]+>"), "").replace("&amp;", "&").replace("&quot;", "\"")
    .ifBlank { shortDescription }

internal class PlayScreen(private val app: ShelfApp) {
    private val query = TextField().apply { id = "page-search" }
    private fun welcome() = emptyMessage(Glyph.SEARCH, tr("play.findAnApp"), tr("play.searchByNameOrLook"))
    private val icons = object : LinkedHashMap<String, Image>(100, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Image>?) = size > 100
    }

    private fun appColumn() = column<App>(tr("common.application"), 220.0) { (val packageName, val displayName) -> displayName.ifBlank { packageName } }.apply {
        setCellFactory {
            object : TableCell<App, String>() {
                private val icon = ImageView().apply { fitWidth = 32.0; fitHeight = 32.0; isPreserveRatio = true }
                private val initial = label("", "app-initial")
                override fun updateItem(value: String?, empty: Boolean) {
                    super.updateItem(value, empty)
                    text = if (empty) null else value
                    tooltip = if (empty) null else Tooltip(value)
                    val url = tableRow?.item?.iconArtwork?.url.orEmpty()
                    graphicTextGap = 10.0
                    initial.text = value.orEmpty().take(1).uppercase()
                    graphic = if (empty) null else initial
                    if (!empty && url.startsWith("https://")) {
                        icon.image = icons.getOrPut(url) { Image(url, 56.0, 56.0, true, true, true) }
                        graphic = icon
                    }
                }
            }
        }
    }

    private val table = TableView<App>().apply {
        id = "play-results"
        selectionModel.selectionMode = SelectionMode.MULTIPLE
        columns.setAll(appColumn(),
            column(tr("common.developer"), 155.0) { it.developerName }, column(tr("play.package"), 220.0) { it.packageName })
        columnResizePolicy = TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN
        placeholder = welcome()
    }
    private val headers = table.columns.toList()
    private var loadNext: (suspend () -> SearchPage)? = null
    private val more = action(tr("play.loadMore")) {
        val next = loadNext
        if (next != null) app.work(tr("play.loadingMoreResults"), next) { page ->
            val firstNew = table.items.size
            table.items.addAll(page.apps)
            if (table.sortOrder.isNotEmpty()) table.sort()
            else if (page.apps.isNotEmpty()) table.scrollTo(firstNew)
            if (page.apps.isEmpty()) app.say(tr("play.noMoreResults"))
            updateResults("play.results", page.next)
        }
    }
    private val resultTitle = label("", "group-title")
    private var resultKey: String? = null
    private fun updateResults(title: String, next: (suspend () -> SearchPage)?) {
        loadNext = next
        more.isDisable = next == null
        resultKey = title
        resultTitle.text = tr("play.resultCount", tr(title), table.items.size)
    }
    private fun results(title: String, apps: List<App>, next: (suspend () -> SearchPage)? = null) {
        table.items.setAll(apps)
        if (apps.isNotEmpty()) {
            if (table.sortOrder.isNotEmpty()) table.sort()
            table.selectionModel.clearAndSelect(0)
            table.scrollTo(0)
        }
        table.placeholder = emptyMessage(Glyph.SEARCH, tr("play.noResults"), tr("play.tryAnotherSearchOrChange"))
        updateResults(title, next)
    }
    private fun search() {
        val term = query.text.trim()
        if (term.isEmpty()) { query.requestFocus(); return }
        app.work(tr("play.searchingGooglePlay"), { app.play.search(term) }) { results("play.results", it.apps, it.next) }
    }
    private fun showDetails(item: App) {
        val title = item.displayName.ifBlank { item.packageName }
        val info = VBox(3.0, label(title, "release-name").apply { tooltip = Tooltip(title) },
            label(item.developerName), row(label(item.packageName, "muted"), copyButton(tr("common.packageName"), item.packageName)))
        val header = row(info, gap = 16.0)
        if (item.iconArtwork.url.startsWith("https://")) {
            header.children.add(0, ImageView(Image(item.iconArtwork.url, 64.0, 64.0, true, true, true)))
        } else {
            header.children.add(0, label(title.take(1).uppercase(), "app-initial").apply { styleClass.add("release-initial") })
        }
        val facts = row().apply { styleClass.add("detail-facts") }
        fun stat(name: String, value: String, width: Double = 96.0) {
            facts.children.add(VBox(4.0, label(name, "detail-key"),
                label(value, "detail-value").apply { tooltip = Tooltip(value) }
            ).apply { prefWidth = width; HBox.setHgrow(this, Priority.ALWAYS) })
        }
        stat(tr("common.version"), item.versionName.ifBlank { tr("common.unknown") }, 158.0)
        stat(tr("common.versionCode"), item.versionCode.toString(), 115.0)
        if (item.size > 0) stat(tr("common.size"), bytes(item.size))
        if (item.rating.average > 0) stat(tr("play.ratingLabel"), tr("play.rating", item.rating.average))
        stat(tr("play.price"), if (item.isFree) tr("play.free") else item.price.ifBlank { "—" })
        val text = item.plainDescription()
        val body = VBox(14.0, header, facts)
        val art = item.screenshots.map { it.url }.filter { it.startsWith("https://") }.take(8)
        if (art.isNotEmpty()) {
            val gallery = HBox(8.0)
            for (url in art) gallery.children.add(ImageView(Image(url, 300.0, 190.0, true, true, true)))
            body.children.add(ScrollPane(gallery).apply { styleClass.add("clean-scroll"); prefViewportHeight = 194.0; isPannable = true; vbarPolicy = ScrollPane.ScrollBarPolicy.NEVER })
        }
        body.children.addAll(label(tr("play.aboutThisApp"), "detail-section"), TextArea(text.ifBlank { tr("play.noDescriptionAvailable") }).apply {
            isEditable = false; isWrapText = true; prefRowCount = if (art.isEmpty()) 10 else 5
            VBox.setVgrow(this, Priority.ALWAYS)
        })
        body.prefWidth = 674.0
        app.dialog<ButtonType>(title, body).apply {
            dialogPane.headerText = null
            isResizable = true
        }.showAndWait()
    }

    private fun packageList() {
        val file = FileChooser().apply { title = tr("play.openAListOfPackage") }.showOpenDialog(app.stage) ?: return
        app.work(tr("play.lookingUpPackages"), {
            val names = packageList(file.toPath())
            require(names.isNotEmpty()) { tr("play.enterOnePackageNamePer") }
            app.play.details(names)
        }) { results("play.packageList", it) }
    }

    fun show() {
        query.promptText = tr("play.appNameOrPackageId")
        more.text = tr("play.loadMore")
        headers.zip(listOf(tr("common.application"), tr("common.developer"), tr("play.package"))).forEach { [col, name] -> col.text = name }
        table.placeholder = if (resultKey == null) welcome() else emptyMessage(Glyph.SEARCH, tr("play.noResults"), tr("play.tryAnotherSearchOrChange"))
        resultTitle.text = resultKey?.let { tr("play.resultCount", tr(it), table.items.size) } ?: tr("play.results")
        more.isDisable = loadNext == null
        query.setOnAction { search() }
        val lookup = action(tr("play.lookUpPackage")) {
            val pkg = query.text.trim()
            if (pkg.isEmpty()) query.requestFocus()
            else app.work(tr("play.lookingUp", pkg), { app.play.details(pkg) }) { results("play.packageDetails", listOf(it)) }
        }
        val details = action(tr("common.details")) {
            table.selectionModel.selectedItem?.let { selected ->
                app.work(tr("play.readingPlayDetails"), { app.play.details(selected.packageName) }) { item ->
                    showDetails(item)
                }
            }
        }
        val download = action(tr("common.download"), "primary") {
            app.downloads.enqueue(table.selectionModel.selectedItems.toList())
        }
        val version = action(tr("common.versions")) {
            table.selectionModel.selectedItem?.let { app.chooseVersion(it) }
        }
        download.disableProperty().bind(table.selectionModel.selectedItemProperty().isNull)
        val single = javafx.beans.binding.Bindings.size(table.selectionModel.selectedItems).isNotEqualTo(1)
        details.disableProperty().bind(single)
        version.disableProperty().bind(single)
        val purchases = action(tr("play.myPurchases")) {
            app.work(tr("play.readingPurchaseHistory"), { app.play.purchases() }) { results("play.purchaseHistory", it) }
        }.apply { isDisable = app.play.email == null }
        val device = deviceDropdown("play-device", playDevice(app.play.profile), playDevices) { selected ->
            // Keep the active device visible until the new session is ready.
            if (selected.id != app.play.profile) Platform.runLater {
                if (scene != null && !isDisabled) switchTarget(app.play.target.copy(deviceId = selected.id))
            }
        }.apply {
            tooltip = Tooltip(tr("play.chooseTheDeviceGooglePlay"))
        }
        val tags = app.play.target.languages
        val extra = if (tags.size > 1) tr("play.extra", tags.size - 1) else ""
        val languages = action(tr("play.languages", tags.first().toLanguageTag(), extra)) { editLanguages() }.apply {
            id = "play-languages"
            tooltip = Tooltip(tags.joinToString("\n", transform = ::languageLabel))
        }
        val preferences = row(label(tr("common.device"), "muted").withIcon(Glyph.PHONE).apply {
            labelFor = device
            minWidth = Region.USE_PREF_SIZE
        }, device.apply {
            minWidth = 160.0
            HBox.setHgrow(this, Priority.ALWAYS)
        }, languages.withIcon(Glyph.GLOBE).apply { minWidth = Region.USE_PREF_SIZE })
        val search = row(searchBox(query), action(tr("play.search"), "primary") { search() }, lookup,
            action(tr("play.openList")) { packageList() }.withIcon(Glyph.FOLDER)).apply {
            // Let the query field shrink first so translated action labels stay readable.
            children.filterIsInstance<Button>().forEach { it.minWidth = Region.USE_PREF_SIZE }
        }
        val panel = VBox(14.0, card(preferences, search).apply { styleClass.add("play-controls") },
            row(resultTitle, spacer(), purchases),
            table, row(details.withIcon(Glyph.INFO), version.withIcon(Glyph.LAYERS), more, spacer(), download.withIcon(Glyph.DOWNLOAD)))
        VBox.setVgrow(table, Priority.ALWAYS)
        app.page(1, tr("nav.play"), app.play.email ?: tr("play.guestSession"), panel,
            action(tr("play.profiles")) { profiles() }.withIcon(Glyph.PERSON), action(tr("play.session")) { session() })
    }

    private fun activate(store: PlayStore) {
        app.play = store
        loadNext = null
        table.items.clear()
        table.placeholder = welcome()
        resultKey = null
        show()
    }

    private fun editLanguages() {
        val picker = LanguagePicker(app.play.target.languages)
        val content = VBox(12.0, picker, label(
            tr("play.thePrimaryLanguageSetsThe"),
            "muted"
        ).apply { isWrapText = true; minHeight = 42.0 }).apply { prefWidth = 440.0 }
        val apply = ButtonType(tr("common.apply"), ButtonBar.ButtonData.OK_DONE)
        val dialog = app.dialog<ButtonType>(tr("play.playLanguages"), content, listOf(ButtonType.CANCEL, apply))
        if (dialog.showAndWait().orElse(null) == apply) switchTarget(app.play.target.copy(languages = picker.languages))
    }

    private fun switchTarget(selected: PlayTarget) {
        val current = app.play
        if (selected == current.target) return
        val saved = current.savedProfile
        val password = if (saved?.passwordProtected == true)
            app.deviceChangePassword(saved, selected) ?: return
        else null
        app.work(tr("play.switchingTo", selected), {
            try {
                Profiles(app.library.root).switchTarget(current, selected, password)
            } finally { password?.fill('\u0000') }
        }) { store ->
            activate(store)
            app.say(if (saved == null) tr("play.using", selected) else tr("play.settingsSaved", selected, saved.name))
        }
    }

    private fun profiles() {
        app.manageProfiles { name, store ->
            activate(store)
            app.say(tr("play.opened", name))
        }
    }

    private fun session() {
        var selectedDevice = playDevice(app.play.profile)
        val device = deviceDropdown("session-device", selectedDevice, playDevices) {
            selectedDevice = it
            text = it.toString()
        }
        val languages = LanguagePicker(app.play.target.languages)
        val email = TextField(app.play.email.orEmpty()).apply { promptText = tr("play.emailAddress") }
        val method = ToggleGroup()
        val aas = RadioButton(tr("play.aasToken")).apply { toggleGroup = method; isSelected = true }
        val access = RadioButton(tr("play.googlePlayOauthToken")).apply { toggleGroup = method }
        val token = PasswordField()
        val hint = label("", "muted").apply {
            isWrapText = true; maxWidth = 410.0; minHeight = 54.0
        }
        fun updateMethod() {
            token.clear()
            token.promptText = if (access.isSelected) tr("play.googlePlayAccessToken") else tr("play.aasToken")
            hint.text = if (access.isSelected)
                tr("play.useAnAccessTokenAlready")
            else tr("play.youCanSaveYourProfile")
        }
        method.selectedToggleProperty().addListener { _, _, _ -> updateMethod() }
        updateMethod()
        val settings = card(heading(tr("play.downloadSettings"), Glyph.PHONE), label(tr("play.deviceForNewSession")), device, languages)
        val account = card(heading(tr("play.googleAccount"), Glyph.PERSON), email, row(aas, access, gap = 16.0), token, hint)
        val form = row(settings, account, gap = 14.0).apply {
            alignment = Pos.TOP_LEFT
            settings.prefWidth = 384.0
            account.prefWidth = 380.0
            hint.maxWidth = 340.0
        }
        val guest = ButtonType(tr("play.useGuest"), ButtonBar.ButtonData.LEFT)
        val signIn = ButtonType(tr("play.signIn"), ButtonBar.ButtonData.OK_DONE)
        val choice = app.dialog<ButtonType>(tr("play.playSession"), form, listOf(ButtonType.CANCEL, guest, signIn)).showAndWait().orElse(null)
        val type = if (access.isSelected) TokenType.AUTH else TokenType.AAS
        val address = email.text.trim()
        val secret = if (choice == signIn) token.text else ""
        token.clear()
        if (choice != guest && choice != signIn) return
        if (choice == signIn && (address.isBlank() || secret.isBlank())) {
            app.alert(tr("play.signIn"), tr("common.enterToken")); return
        }
        val deviceId = selectedDevice.id
        val locales = languages.languages
        app.work(tr("play.openingPlaySession"), {
            PlayStore(deviceId, locales.first(), locales.drop(1)).also { if (choice == signIn) it.signIn(address, secret, type) }
        }) { store ->
            activate(store)
            app.say(tr("play.playSessionReady"))
            // Let the sign-in job finish before the dialog can start a save job.
            if (choice == signIn && store.session != null) Platform.runLater {
                if (app.stage.isShowing && app.play === store) {
                    app.saveProfile(Profiles(app.library.root), afterSignIn = true)
                }
            }
        }
    }
}
