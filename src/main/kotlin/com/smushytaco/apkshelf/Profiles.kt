package com.smushytaco.apkshelf

import com.aurora.gplayapi.session.AuthenticatedSession
import com.smushytaco.apkshelf.platform.DesktopPlatform
import com.smushytaco.apkshelf.platform.SecureStorage
import com.smushytaco.apkshelf.platform.VaultUnavailable
import com.smushytaco.argonlane.config.Version
import com.smushytaco.argonlane.kotlin.MiB
import com.smushytaco.argonlane.kotlin.argon2id
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.SecureRandom
import java.util.*
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.path.*

// Keep the encrypted revision that was opened, never the profile password.
class SavedProfile internal constructor(
    val name: String, val passwordProtected: Boolean, internal val encoded: ByteArray
)

class Profiles internal constructor(
    root: Path, private val desktop: DesktopPlatform, private val storage: SecureStorage,
    private val restore: suspend (PlayStore, AuthenticatedSession) -> Unit = PlayStore::restore
) {
    constructor(root: Path) : this(root, DesktopPlatform.current, SecureStorage.system)
    internal val windows get() = desktop == DesktopPlatform.WINDOWS
    internal val provider get() = when (desktop) {
        DesktopPlatform.WINDOWS -> tr("profiles.windowsAccountDpapi")
        DesktopPlatform.MAC -> tr("profiles.appleKeychain")
        DesktopPlatform.LINUX -> tr("profiles.secretService")
    }
    internal fun systemAvailable() = windows || storage.available()
    private val folder = root.resolve("profiles")
    private val random = SecureRandom()
    private val legacyHeader = "APKS1".encodeToByteArray()
    private val header = "APKS2".encodeToByteArray()
    private val windowsHeader = "APKW1".encodeToByteArray()
    private val startupFile = folder.resolve("startup.txt")
    internal companion object {
        val validName = Regex("[A-Za-z0-9][A-Za-z0-9 _-]{0,47}")

        // These parameters are part of the APKS2 file format. Changing them requires a new header.
        private val profileKdf by lazy {
            argon2id {
                version = Version.V13
                memory = 64.MiB
                iterations = 3
                parallelism = 4
            }
        }
    }

    fun names(): List<String> = if (folder.isDirectory()) folder.listDirectoryEntries("profile-*.shelf")
        .map { it.name.removePrefix("profile-").removeSuffix(".shelf") }.filter(validName::matches).sorted() else emptyList()

    private fun path(name: String): Path {
        require(validName.matches(name)) { tr("profiles.useLettersDigitsSpacesHyphens") }
        return folder.resolve("profile-$name.shelf")
    }

    fun isWindows(name: String): Boolean = path(name).inputStream().use {
        it.readNBytes(windowsHeader.size).contentEquals(windowsHeader)
    }

    internal fun isProtected(name: String) = path(name).inputStream().use {
        val bytes = it.readNBytes(windowsHeader.size)
        bytes.contentEquals(windowsHeader) || SecureStorage.recognizes(bytes)
    }

    internal fun canStart(name: String) = path(name).inputStream().use {
        val bytes = it.readNBytes(windowsHeader.size)
        if (windows) bytes.contentEquals(windowsHeader) else SecureStorage.recognizes(bytes)
    }

    internal fun saveProtected(name: String, session: AuthenticatedSession): SavedProfile {
        if (windows) return saveWindows(name, session)
        val file = path(name)
        require(!file.exists()) { tr("profiles.aProfileWithThatName") }
        if (!systemAvailable()) throw VaultUnavailable()
        val bytes = withSessionBytes(session) { data -> storage.create(name, data) { write(file, it) } }
        return SavedProfile(name, false, bytes)
    }

    // Only a vault failure should offer another protection method. Preserve file and validation errors.
    internal fun trySaveProtected(name: String, session: AuthenticatedSession): SavedProfile? = try {
        saveProtected(name, session)
    } catch (_: VaultUnavailable) {
        null
    }

    private inline fun <T> withSessionBytes(session: AuthenticatedSession, block: (ByteArray) -> T): T {
        val data = Json.encodeToString(AuthenticatedSession.serializer(), session).encodeToByteArray()
        return try { block(data) } finally { data.fill(0) }
    }

    internal fun readProtected(name: String, bytes: ByteArray = path(name).readBytes()): AuthenticatedSession {
        if (windows && bytes.take(windowsHeader.size).toByteArray().contentEquals(windowsHeader)) return decodeWindows(name, bytes)
        require(!windows && SecureStorage.recognizes(bytes)) { tr("profiles.vaultUnavailable") }
        val data = storage.open(name, bytes)
        return try { Json.decodeFromString(AuthenticatedSession.serializer(), data.decodeToString()) }
        finally { data.fill(0) }
    }

    fun startupName(): String? {
        if (!startupFile.isRegularFile()) return null
        return startupFile.inputStream().use { it.readNBytes(49).decodeToString() }.takeIf(validName::matches)
    }

    fun setStartup(name: String?) {
        if (name == null) {
            startupFile.deleteIfExists()
            return
        }
        require(canStart(name)) { if (windows) tr("profiles.onlyWindowsProtectedProfilesCan") else tr("profiles.vaultUnavailable") }
        write(startupFile, name.encodeToByteArray(), replace = true)
    }

    private fun write(target: Path, bytes: ByteArray, replace: Boolean = false) {
        folder.createDirectories()
        val tmp = Files.createTempFile(folder, ".profile-", ".tmp")
        try {
            tmp.writeBytes(bytes)
            if (replace) Files.move(tmp, target, ATOMIC_MOVE, REPLACE_EXISTING)
            else Files.move(tmp, target)
        } catch (_: java.nio.file.FileAlreadyExistsException) {
            throw IllegalArgumentException(tr("profiles.aProfileWithThatName"))
        } finally { tmp.deleteIfExists() }
    }

    // Bind each encrypted blob to this application, format and profile name.
    private fun context(name: String) = "APK Shelf/APKW1/${name.lowercase()}".encodeToByteArray()

    private inline fun <T> windows(block: () -> T): T = try {
        block()
    } catch (_: LinkageError) {
        error(tr("profiles.windowsDataProtectionIsUnavailable"))
    }

    private fun encodeWindows(name: String, session: AuthenticatedSession): ByteArray {
        val data = Json.encodeToString(AuthenticatedSession.serializer(), session).encodeToByteArray()
        try {
            val protected = try { windows { WindowsDpapi.protect(data, context(name)) } }
                catch (e: IllegalStateException) { throw VaultUnavailable(e) }
            return windowsHeader + protected
        } finally { data.fill(0) }
    }

    fun saveWindows(name: String, session: AuthenticatedSession): SavedProfile {
        val encoded = encodeWindows(name, session)
        write(path(name), encoded)
        return SavedProfile(name, false, encoded)
    }

    private fun decodeWindows(name: String, bytes: ByteArray): AuthenticatedSession {
        require(bytes.size > windowsHeader.size && bytes.copyOf(windowsHeader.size).contentEquals(windowsHeader)) {
            tr("profiles.aWindowsProtectedProfileIs")
        }
        val data = windows {
            WindowsDpapi.unprotect(bytes.copyOfRange(windowsHeader.size, bytes.size), context(name))
        }
        return try { Json.decodeFromString(AuthenticatedSession.serializer(), data.decodeToString()) }
        finally { data.fill(0) }
    }

    fun readWindows(name: String) = decodeWindows(name, path(name).readBytes())

    suspend fun open(name: String, password: CharArray? = null, deviceId: String? = null, languages: List<Locale>? = null): PlayStore {
        val original = path(name).readBytes()
        val session = if (password != null) decodePassword(original, password) else readProtected(name, original)
        val store = PlayStore(session.device.id, session.locale, session.additionalLocales)
        val saved = SavedProfile(name, password != null, original)
        store.savedProfile = saved
        val requested = PlayTarget(deviceId ?: store.profile, languages ?: store.target.languages)
        if (requested != store.target) {
            // A new device needs its own check-in. Skip validation of the old device.
            store.useSession(session)
            return switchTarget(store, requested, password)
        }
        restore(store, session)
        val renewed = store.session ?: return store
        val needsUpdate = if (password == null) renewed.authToken != session.authToken
            else original.copyOf(legacyHeader.size).contentEquals(legacyHeader)
        if (needsUpdate) {
            store.savedProfile = replace(saved, renewed, password)
        }
        return store
    }

    private suspend fun replace(saved: SavedProfile, session: AuthenticatedSession, password: CharArray?): SavedProfile {
        val target = path(saved.name)
        val encoded = if (saved.passwordProtected) encodePassword(requireNotNull(password), session)
            else if (windows) encodeWindows(saved.name, session)
            else withSessionBytes(session) { storage.update(saved.name, saved.encoded, it) }
        currentCoroutineContext().ensureActive()
        check(target.isRegularFile() && target.readBytes().contentEquals(saved.encoded)) {
            tr("profiles.thisProfileHasChangedOr")
        }
        write(target, encoded, replace = true)
        return SavedProfile(saved.name, saved.passwordProtected, encoded)
    }

    internal suspend fun switchDevice(
        current: PlayStore, deviceId: String, password: CharArray? = null,
        establish: suspend (PlayStore, AuthenticatedSession) -> AuthenticatedSession = PlayStore::reconnect
    ) = switchTarget(current, current.target.copy(deviceId = deviceId), password, establish)

    internal suspend fun switchTarget(
        current: PlayStore, target: PlayTarget, password: CharArray? = null,
        establish: suspend (PlayStore, AuthenticatedSession) -> AuthenticatedSession = PlayStore::reconnect
    ): PlayStore {
        if (target == current.target) return current
        val next = PlayStore(target.deviceId, target.languages.first(), target.languages.drop(1))
        val previous = current.session ?: return next
        val saved = current.savedProfile
        if (saved?.passwordProtected == true) {
            // Verify before contacting Play so a typo cannot silently change the password.
            decodePassword(saved.encoded, requireNotNull(password) { tr("profiles.enterTheProfilePassword") })
        }
        val candidate = establish(next, previous)
        currentCoroutineContext().ensureActive()
        check(candidate.email.equals(previous.email, ignoreCase = true)) { tr("profiles.googlePlayReturnedADifferent") }
        next.useSession(candidate)
        if (saved != null) next.savedProfile = replace(saved, candidate, password)
        return next
    }

    private fun legacyKey(password: CharArray, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, 600_000, 256)
        val raw = try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
            finally { spec.clearPassword() }
        return try { SecretKeySpec(raw, "AES") } finally { raw.fill(0) }
    }

    private fun cipher(mode: Int, format: ByteArray, password: CharArray, salt: ByteArray, iv: ByteArray): Cipher {
        val key = when {
            format.contentEquals(header) -> profileKdf.deriveSecretKey(password, salt, "AES", 32)
            mode == Cipher.DECRYPT_MODE && format.contentEquals(legacyHeader) -> legacyKey(password, salt)
            else -> throw IllegalArgumentException(tr("profiles.unrecognizedProfileFormat"))
        }
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(128, iv))
            updateAAD(format)
        }
    }

    fun save(name: String, password: CharArray, session: AuthenticatedSession): SavedProfile {
        val encoded = encodePassword(password, session)
        write(path(name), encoded)
        return SavedProfile(name, true, encoded)
    }

    private fun encodePassword(password: CharArray, session: AuthenticatedSession): ByteArray {
        require(password.isNotEmpty()) { tr("profiles.enterAPasswordToProtect") }
        val salt = ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        val cipher = cipher(Cipher.ENCRYPT_MODE, header, password, salt, iv)
        val encrypted = withSessionBytes(session) { cipher.doFinal(it) }
        return header + salt + iv + encrypted
    }

    fun read(name: String, password: CharArray): AuthenticatedSession = decodePassword(path(name).readBytes(), password)

    private fun decodePassword(encoded: ByteArray, password: CharArray): AuthenticatedSession {
        val input = ByteBuffer.wrap(encoded)
        require(input.remaining() >= header.size + 44) {
            tr("profiles.unrecognizedProfileFormat")
        }
        val format = ByteArray(header.size).also(input::get)
        val salt = ByteArray(16).also(input::get)
        val iv = ByteArray(12).also(input::get)
        val cipher = cipher(Cipher.DECRYPT_MODE, format, password, salt, iv)
        val data = try { cipher.doFinal(encoded, input.position(), input.remaining()) }
            catch (e: AEADBadTagException) { throw IllegalArgumentException(tr("profiles.thePasswordOrProfileFile"), e) }
        return try { Json.decodeFromString(AuthenticatedSession.serializer(), data.decodeToString()) }
            finally { data.fill(0) }
    }

    fun remove(name: String) {
        val target = path(name)
        val startup = name.equals(startupName(), ignoreCase = true)
        if (!windows && target.isRegularFile()) {
            val bytes = target.readBytes()
            if (SecureStorage.recognizes(bytes)) storage.remove(name, bytes)
        }
        target.deleteExisting()
        if (startup) setStartup(null)
    }
}
