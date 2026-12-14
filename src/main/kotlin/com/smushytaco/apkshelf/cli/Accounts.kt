@file:Suppress("kotlin:S1192")

package com.smushytaco.apkshelf.cli

import com.aurora.gplayapi.session.TokenType
import com.smushytaco.apkshelf.*
import com.smushytaco.apkshelf.platform.VaultUnavailable
import kotlinx.coroutines.CancellationException

private fun Invocation.password(saving: Boolean): CharArray {
    val key = if (saving && (a.has("profile") || shell?.store?.savedProfile?.passwordProtected == true)) "APK_SHELF_NEW_PROFILE_PASSWORD" else "APK_SHELF_PROFILE_PASSWORD"
    val supplied = env(key)?.takeIf { it.isNotEmpty() }?.toCharArray()
    val prompt = if (saving) tr("profiles.chooseAProfilePassword") else tr("profiles.enterTheProfilePassword")
    return supplied ?: (if (a.unattended) null else terminal()?.readPassword("%s ", prompt))
        ?: throw Failure(4, "$prompt  $key")
}

private inline fun <T> authenticate(action: () -> T): T = try {
    action()
} catch (e: CancellationException) {
    throw e
} catch (e: Failure) {
    throw e
} catch (_: VaultUnavailable) {
    throw Failure(4, tr("profiles.vaultUnavailable"))
} catch (e: Exception) {
    // Service exceptions can contain account data, headers or request URLs.
    val passwordError = tr("profiles.thePasswordOrProfileFile")
    throw Failure(4, if (e.message == passwordError) passwordError else tr("store.googlePlayRejectedTheSign"))
}

internal suspend fun Invocation.play(): PlayStore {
    val languages = a["languages"]?.let {
        try { parseLanguages(it) } catch (_: Exception) { invalid("--languages") }
    }
    val device = a["device-profile"]
    if (device != null && playDevices.none { it.id == device }) invalid("--device-profile")
    if (shell != null) {
        shell.bind(home)
        val current = shell.store
        val next = if (current == null || a.has("profile") || a.has("guest") || a.has("sign-in")) {
            openPlay(device, languages)
        } else {
            val target = PlayTarget(device ?: current.target.deviceId, languages ?: current.target.languages)
            if (target == current.target) return current
            val key = if (current.savedProfile?.passwordProtected == true) password(false) else null
            try { authenticate { profiles.switchTarget(current, target, key) } }
            finally { key?.fill('\u0000') }
        }
        shell.store = next
        return next
    }
    return openPlay(device, languages)
}

private suspend fun Invocation.openPlay(device: String?, languages: List<java.util.Locale>?): PlayStore {
    val guest = a.has("guest")
    val signIn = a["sign-in"]
    if (signIn != null) {
        val console = terminal() ?: throw Failure(4, tr("cli.unattended"))
        val store = if (languages == null) PlayStore(device) else PlayStore(device, languages.first(), languages.drop(1))
        val address = console.readLine("%s ", tr("play.emailAddress"))?.trim().orEmpty()
        if (address.isBlank()) throw Failure(130, tr("common.cancelled"))
        val type = if (signIn == "access") TokenType.AUTH else TokenType.AAS
        val label = if (type == TokenType.AUTH) tr("play.googlePlayAccessToken") else tr("play.aasToken")
        val secret = console.readPassword("%s ", label) ?: throw Failure(130, tr("common.cancelled"))
        try {
            if (secret.isEmpty()) throw Failure(130, tr("common.cancelled"))
            authenticate { store.signIn(address, String(secret), type) }
        } finally { secret.fill('\u0000') }
        if (a.name != "profile-save") offerSave(store, console)
        return store
    }
    val email = env("APK_SHELF_EMAIL")?.takeIf { it.isNotBlank() }
    val aas = env("APK_SHELF_AAS_TOKEN")?.takeIf { it.isNotBlank() }
    val token = env("APK_SHELF_PLAY_ACCESS_TOKEN")?.takeIf { it.isNotBlank() }
    val credentials = email != null || aas != null || token != null
    val profile = a["profile"] ?: if (!guest && !credentials && a.name != "profile-save") startupProfile() else null
    if (profile != null) {
        if (profile !in profiles.names()) missing(profile)
        val key = if (profiles.isProtected(profile)) null else password(false)
        return try {
            authenticate { profiles.open(profile, key, device, languages) }
        } finally { key?.fill('\u0000') }
    }
    val store = if (languages == null) PlayStore(device) else PlayStore(device, languages.first(), languages.drop(1))
    if (!guest && credentials) {
        if (email == null || (aas == null) == (token == null)) throw Failure(4,
            "${tr("common.enterToken")}  APK_SHELF_EMAIL + (APK_SHELF_AAS_TOKEN | APK_SHELF_PLAY_ACCESS_TOKEN)")
        authenticate {
            if (token != null) store.signIn(email, token, TokenType.AUTH)
            else store.signIn(email, requireNotNull(aas))
        }
    }
    if (store.session != null && !a.unattended && a.name != "profile-save") terminal()?.let { offerSave(store, it) }
    return store
}

private fun Invocation.offerSave(store: PlayStore, console: java.io.Console) {
    if (!ask(console, tr("profiles.saveThisProfile"))) return
    val name = console.readLine("%s ", tr("profiles.profileName"))?.trim().orEmpty()
    if (name.isBlank()) return
    checkName(name)
    val system = profiles.systemAvailable() &&
        ask(console, "${profiles.provider}  ${tr("profiles.deviceAccess")}")
    val startup = system && ask(console, tr("profiles.signInAutomaticallyOnStartup"))
    saveSession(store, name, system, startup)
}

private fun Invocation.checkName(name: String) {
    if (!Profiles.validName.matches(name)) throw Failure(2, tr("profiles.useLettersDigitsSpacesHyphens"))
    if (profiles.names().any { it.equals(name, true) }) throw Failure(2, tr("profiles.aProfileWithThatName"))
}

private fun Invocation.saveSession(store: PlayStore, name: String, system: Boolean, startup: Boolean) {
    val session = store.session ?: throw Failure(4, tr("common.enterToken"))
    if (system) {
        val saved = profiles.trySaveProtected(name, session)
        if (saved != null) {
            store.savedProfile = saved
            if (startup) profiles.setStartup(name)
            return
        }
        val console = if (a.unattended) null else terminal()
        val reason = tr("profiles.vaultUnavailable") + if (startup) "  ${tr("profiles.automaticSignInIsOff")}" else ""
        if (console == null || !ask(console, "$reason  ${tr("profiles.unlockWithAPasswordYou")}"))
            throw Failure(4, reason)
    }
    val key = password(true)
    try { store.savedProfile = profiles.save(name, key, session) } finally { key.fill('\u0000') }
}

internal suspend fun Invocation.account() {
    fun report(name: String) {
        output.row(ProfileResult(name, if (profiles.isProtected(name)) "system" else "password",
            profiles.startupName() == name))
    }
    when (a.name) {
        "profiles" -> batch(profiles.names(), ::report)
        "session" -> {
            val store = play()
            output.row(SessionResult(store.session != null, store.savedProfile?.name, store.email, store.target.fields()))
        }
        "profile-save" -> {
            val name = words.single()
            checkName(name)
            if (a.has("password") && (a.has("startup") || a.has("system"))) invalid("--password")
            val store = play()
            if (store.session == null) throw Failure(4, tr("common.enterToken"))
            val system = a.has("system") || a.has("startup") || (!a.has("password") && profiles.systemAvailable())
            saveSession(store, name, system, a.has("startup"))
            report(name)
        }
        "profile-delete" -> {
            confirm(tr("profiles.deleteSavedProfile"))
            batch(words) { name ->
                if (name !in profiles.names()) missing(name)
                profiles.remove(name)
                if (shell?.store?.savedProfile?.name == name) shell.store = PlayStore()
                output.row(DeletedProfile(name))
            }
        }
        "startup" -> {
            val name = words.singleOrNull()
            if (name != null && a.has("off")) invalid("--off")
            if (name != null && name !in profiles.names()) missing(name)
            if (name != null && !profiles.canStart(name)) throw Failure(4,
                if (profiles.windows) tr("profiles.onlyWindowsProtectedProfilesCan") else tr("profiles.vaultUnavailable"))
            if (name != null || a.has("off")) profiles.setStartup(name)
            output.row(StartupResult(profiles.startupName()))
        }
    }
}
