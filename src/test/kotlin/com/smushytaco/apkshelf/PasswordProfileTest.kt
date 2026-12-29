package com.smushytaco.apkshelf

import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.session.AuthenticatedSession
import com.smushytaco.apkshelf.platform.DesktopPlatform
import com.smushytaco.apkshelf.platform.SecureStorage
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.HexFormat
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.path.createDirectories
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes

class PasswordProfileTest {
    @TempDir lateinit var home: Path
    private val file get() = home.resolve("profiles/profile-Travel.shelf")
    private val password = "test-é-旅🔑".toCharArray()
    private val session = AuthenticatedSession(
        email = "test@example.invalid", authToken = "test-access", aasToken = "test-renewal",
        device = DeviceRegistry.default, locale = Locale.US, gsfId = "test-id",
        deviceConfigToken = "test-config", checkinConsistencyToken = "test-checkin"
    )

    // Fixed test vectors keep the file format independent of the current writer and library defaults.
    private fun fixture(version: String): ByteArray {
        val header = version.encodeToByteArray()
        val salt = ByteArray(16) { it.toByte() }
        val iv = ByteArray(12) { it.toByte() }
        val hex = when (version) {
            // JDK PBKDF2-HMAC-SHA256, 600,000 iterations.
            "APKS1" -> "5733ae1c52519b447d61e78977b86c1596b123cae9c93a880576ea32ef4a2903"
            // Bouncy Castle Argon2id v1.3, 65536 KiB, three passes, four lanes.
            "APKS2" -> "6f28795a79170463904a7ba260ed18e8aefb06878f0a841b88d4372dbaa87c53"
            else -> error(version)
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(HexFormat.of().parseHex(hex), "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(header)
        val data = Json.encodeToString(AuthenticatedSession.serializer(), session).encodeToByteArray()
        return (header + salt + iv + cipher.doFinal(data)).also {
            file.parent.createDirectories()
            file.writeBytes(it)
        }
    }

    private fun profiles(restore: suspend (PlayStore, AuthenticatedSession) -> Unit = PlayStore::useSession) =
        Profiles(home, DesktopPlatform.current, SecureStorage.system, restore)

    @Test
    fun newProfilesUseFreshSaltsAndNonces() {
        val profiles = profiles()
        val first = profiles.save("First", password, session).encoded
        val second = profiles.save("Second", password, session).encoded
        assertEquals("APKS2", first.decodeToString(0, 5))
        assertFalse(first.copyOfRange(5, 21).contentEquals(second.copyOfRange(5, 21)))
        assertFalse(first.copyOfRange(21, 33).contentEquals(second.copyOfRange(21, 33)))
    }

    @Test
    fun upgradesLegacyProfileOnlyAfterSuccessfulRestore() = runBlocking {
        val original = fixture("APKS1")
        assertEquals(session.authToken, profiles().read("Travel", password).authToken)
        assertArrayEquals(original, file.readBytes())
        val store = profiles().open("Travel", password)
        val upgraded = file.readBytes()
        assertEquals("APKS2", upgraded.decodeToString(0, 5))
        assertArrayEquals(upgraded, requireNotNull(store.savedProfile).encoded)
        assertEquals(session.aasToken, profiles().open("Travel", password).session?.aasToken)
        assertArrayEquals(upgraded, file.readBytes())
    }

    @Test
    fun failedUnlockOrRestoreLeavesLegacyProfileIntact() {
        val original = fixture("APKS1")
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { profiles().open("Travel", "wrong".toCharArray()) }
        }
        assertArrayEquals(original, file.readBytes())
        val rejected = profiles { _, _ -> error("Session rejected") }
        assertThrows(IllegalStateException::class.java) { runBlocking { rejected.open("Travel", password) } }
        assertArrayEquals(original, file.readBytes())
    }

    @Test
    fun upgradeDoesNotOverwriteAProfileChangedDuringSignIn() {
        fixture("APKS1")
        val newer = profiles().save("Other", password, session.copy(authToken = "updated")).encoded
        val profiles = profiles { store, previous ->
            store.useSession(previous)
            file.writeBytes(newer)
        }
        assertThrows(IllegalStateException::class.java) { runBlocking { profiles.open("Travel", password) } }
        assertArrayEquals(newer, file.readBytes())
    }

    @Test
    fun readsArgon2idVectorAndRejectsAlteredProfiles() {
        val original = fixture("APKS2")
        val profiles = profiles()
        assertEquals(session.authToken, profiles.read("Travel", password).authToken)
        for (index in listOf(4, original.lastIndex)) {
            file.writeBytes(original.copyOf().also { it[index] = it[index].inc() })
            assertThrows(IllegalArgumentException::class.java) { profiles.read("Travel", password) }
        }
    }
}
