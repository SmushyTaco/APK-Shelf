@file:Suppress("kotlin:S1192")

package com.smushytaco.apkshelf

import javafx.scene.control.*
import javafx.scene.layout.VBox
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun note(text: String) = label(text, "muted").apply {
    isWrapText = true
    maxWidth = 448.0
}

internal fun ShelfApp.manageProfiles(opened: (String, PlayStore) -> Unit) {
    val profiles = Profiles(library.root)
    val names = profiles.names()
    val startup = profiles.startupName()
    if (names.isEmpty() && startup == null) {
        if (play.session != null) saveProfile(profiles)
        else alert(tr("profiles.savedProfiles"), tr("profiles.signInUnderSessionYoull"))
        return
    }
    val list = ComboBox<String>().apply {
        items.setAll(names)
        value = play.savedProfile?.name?.takeIf { it in names } ?: startup?.takeIf { it in names } ?: names.firstOrNull()
        maxWidth = Double.MAX_VALUE
        promptText = tr("profiles.noSavedProfiles")
    }
    val password = PasswordField().apply { promptText = tr("profiles.profilePassword") }
    val protection = note("")
    val toggle = Button(tr("profiles.useAtStartup"))
    val startupPanel = card(heading(tr("profiles.automaticSignIn"), Glyph.UPDATE),
        note(startup?.let { tr("profiles.apkShelfSignsInAs", it) } ?: tr("profiles.automaticSignInIsOff")))
    val form = VBox(14.0, card(heading(tr("profiles.savedProfile"), Glyph.PERSON), list, protection, password), startupPanel)
    form.prefWidth = 490.0
    val open = ButtonType(tr("profiles.openProfile"), ButtonBar.ButtonData.OK_DONE)
    val remove = ButtonType(tr("profiles.deleteProfile"), ButtonBar.ButtonData.LEFT)
    val save = ButtonType(tr("profiles.saveCurrentSession"), ButtonBar.ButtonData.LEFT)
    val actions = mutableListOf(ButtonType.CANCEL)
    if (names.isNotEmpty()) actions.addAll(listOf(remove, open))
    if (play.session != null) actions.add(save)
    val dialog = dialog<ButtonType>(tr("profiles.savedProfiles"), form, actions)
    if (names.isNotEmpty()) dialog.dialogPane.lookupButton(remove).styleClass.add("danger")
    @Suppress("kotlin:S1125")
    var vaultReady: Boolean? = if (profiles.windows) true else null
    fun syncSelection() {
        password.clear()
        val managed = list.value?.let { runCatching { profiles.isProtected(it) }.getOrDefault(false) } == true
        protection.text = when {
            list.value == null -> tr("profiles.theStartupProfileIsMissing")
            managed && (!profiles.canStart(list.value) || vaultReady == false) -> tr("profiles.vaultUnavailable")
            managed -> if (profiles.windows) tr("profiles.windowsProtectionOpensWithYour") else profiles.provider
            else -> tr("profiles.passwordProtectionEnterThePassword")
        }
        password.isVisible = !managed && list.value != null
        password.isManaged = password.isVisible
        toggle.isDisable = !managed || vaultReady != true || !profiles.canStart(list.value) || list.value == startup
        if (names.isNotEmpty()) {
            val button = dialog.dialogPane.lookupButton(open)
            button.disableProperty().unbind()
            if (managed) button.isDisable = !profiles.canStart(list.value)
            else button.disableProperty().bind(password.textProperty().isEmpty)
        }
        dialog.dialogPane.scene?.window?.sizeToScene()
    }
    fun changeStartup(name: String?) {
        dialog.close()
        work(tr("profiles.savingSignInPreference"), { profiles.setStartup(name) }) {
            say(if (name == null) tr("profiles.automaticSignInDisabled") else tr("profiles.willSignInAs", name))
        }
    }
    toggle.setOnAction { changeStartup(list.value) }
    val controls = row(toggle)
    if (startup != null) controls.children.add(action(tr("profiles.turnOffAutomaticSignIn")) { changeStartup(null) })
    startupPanel.children.add(controls)
    list.setOnAction { syncSelection() }
    syncSelection()
    if (!profiles.windows && names.isNotEmpty()) scope.launch {
        vaultReady = withContext(dispatchers.io) { profiles.systemAvailable() }
        // Never clear a password the user has started entering while the check was in flight.
        if (dialog.isShowing && !password.isVisible) syncSelection()
    }
    val answer = dialog.showAndWait().orElse(null)
    val key = if (answer == open && password.isVisible) password.text.toCharArray() else null
    password.clear()
    if (answer == save) {
        saveProfile(profiles)
        return
    }
    val selected = list.value ?: return
    if (answer == remove) {
        val confirm = dialog<ButtonType>(tr("profiles.deleteSavedProfile"), note(tr("profiles.removeTheStoredSignIn", selected)),
            listOf(ButtonType.CANCEL, ButtonType.OK))
        if (confirm.showAndWait().orElse(null) == ButtonType.OK) {
            work(tr("profiles.deletingSavedProfile"), { profiles.remove(selected) }) {
                if (play.savedProfile?.name == selected) play.savedProfile = null
                say(tr("profiles.deleted", selected))
            }
        }
    } else if (answer == open) {
        work(tr("profiles.openingSavedSession"), {
            try { profiles.open(selected, key) } finally { key?.fill('\u0000') }
        }) { opened(selected, it) }
    }
}

internal fun ShelfApp.saveProfile(profiles: Profiles, afterSignIn: Boolean = false) {
    val session = play.session ?: return
    scope.launch {
        val available = withContext(dispatchers.io) { profiles.systemAvailable() }
        if (play.session === session && stage.isShowing) showSaveProfile(profiles, afterSignIn, available)
    }
}

private fun ShelfApp.showSaveProfile(profiles: Profiles, afterSignIn: Boolean, available: Boolean,
                                     retryName: String? = null) {
    val session = play.session ?: return
    val existing = profiles.names().map { it.lowercase() }.toSet()
    val name = TextField().apply {
        promptText = tr("profiles.profileName")
        if (retryName != null) text = retryName
        else if (afterSignIn) text = generateSequence(1) { it + 1 }
            .map { tr("profiles.defaultName", it.toString()).takeIf { value -> Profiles.validName.matches(value) } ?: it.toString() }.first { it.lowercase() !in existing }
    }
    val group = ToggleGroup()
    val managed = RadioButton(profiles.provider).apply { toggleGroup = group; isSelected = available }
    val locked = RadioButton(tr("profiles.profilePassword")).apply { toggleGroup = group; isSelected = !available }
    val startup = CheckBox(tr("profiles.signInAutomaticallyOnStartup")).apply {
        isSelected = available && profiles.startupName() == null
        disableProperty().bind(managed.selectedProperty().not())
    }
    val password = PasswordField().apply {
        promptText = tr("profiles.chooseAProfilePassword")
        disableProperty().bind(managed.selectedProperty())
    }
    val protection = if (profiles.windows) tr("profiles.anyoneUsingYourWindowsLogin") else tr("profiles.deviceAccess")
    val systemPanel = if (available) card(managed, note(protection), startup) else note(tr("profiles.vaultUnavailable"))
    val passwordPanel = card(locked, note(tr("profiles.unlockWithAPasswordYou")), password)
    val form = VBox(12.0, label(tr("profiles.profileName")), name, systemPanel, passwordPanel)
    form.prefWidth = 480.0
    val save = ButtonType(tr("profiles.saveProfile"), ButtonBar.ButtonData.OK_DONE)
    if (session.aasToken.isNullOrBlank()) {
        form.children.add(
            note(tr("profiles.thisProfileWorksUntilThe")))
    }
    val dismiss = if (afterSignIn) ButtonType(tr("profiles.notNow"), ButtonBar.ButtonData.CANCEL_CLOSE) else ButtonType.CANCEL
    val title = if (afterSignIn) tr("profiles.saveThisProfile") else tr("profiles.saveSessionTitle")
    val dialog = dialog<ButtonType>(title, form, listOf(dismiss, save))
    if (afterSignIn) {
        form.children.add(0, note(tr("profiles.youreSignedInChooseNot")))
        dialog.setOnShown { name.requestFocus(); name.selectAll() }
    }
    if (retryName != null) dialog.setOnShown { password.requestFocus() }
    val submit = dialog.dialogPane.lookupButton(save)
    val duplicate = javafx.beans.binding.Bindings.createBooleanBinding({
        name.text.trim().lowercase() in existing
    }, name.textProperty())
    val warning = note(tr("profiles.thisProfileNameIsAlready")).apply {
        styleClass.add("transfer-error")
        visibleProperty().bind(duplicate)
        managedProperty().bind(visibleProperty())
    }
    form.children.add(form.children.indexOf(name) + 1, warning)
    duplicate.addListener { _, _, _ -> dialog.dialogPane.scene?.window?.sizeToScene() }
    submit.disableProperty().bind(name.textProperty().isEmpty.or(duplicate).or(locked.selectedProperty().and(password.textProperty().isEmpty)))
    locked.setOnAction { startup.isSelected = false; password.requestFocus() }
    val confirmed = dialog.showAndWait().orElse(null) == save
    val key = if (confirmed && locked.isSelected) password.text.toCharArray() else null
    password.clear()
    if (!confirmed) {
        if (afterSignIn) say(tr("profiles.signedInForThisSession"))
        return
    }
    val alias = name.text.trim()
    val auto = managed.isSelected && startup.isSelected
    work(tr("profiles.encryptingProfile"), {
        if (key == null) {
            profiles.trySaveProtected(alias, session)?.also { if (auto) profiles.setStartup(alias) }
        } else {
            try { profiles.save(alias, key, session) } finally { key.fill('\u0000') }
        }
    }) { saved ->
        if (saved == null) {
            // Let the previous work job finish before opening the password-only retry dialog.
            javafx.application.Platform.runLater {
                if (play.session === session && stage.isShowing)
                    showSaveProfile(profiles, afterSignIn, available = false, retryName = alias)
            }
            return@work
        }
        play.savedProfile = saved
        say(if (auto) tr("profiles.automaticSignInSaved", alias) else tr("common.saved", alias))
    }
}

internal fun ShelfApp.deviceChangePassword(profile: SavedProfile, target: PlayTarget): CharArray? {
    val password = PasswordField().apply { promptText = tr("profiles.profilePassword") }
    val form = VBox(12.0, label(target.deviceName, "section-title"), note(target.languageSummary),
        note(tr("profiles.enterThePasswordFor", profile.name)), password)
    val switch = ButtonType(tr("common.apply"), ButtonBar.ButtonData.OK_DONE)
    val prompt = dialog<ButtonType>(tr("profiles.updateProfile"), form, listOf(ButtonType.CANCEL, switch))
    prompt.dialogPane.lookupButton(switch).disableProperty().bind(password.textProperty().isEmpty)
    prompt.setOnShown { password.requestFocus() }
    return try {
        if (prompt.showAndWait().orElse(null) == switch) password.text.toCharArray() else null
    } finally { password.clear() }
}
