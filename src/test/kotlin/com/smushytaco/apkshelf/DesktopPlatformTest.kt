package com.smushytaco.apkshelf

import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.session.AuthenticatedSession
import com.smushytaco.apkshelf.platform.*
import com.smushytaco.apkshelf.platform.DesktopPlatform.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.*
import java.util.concurrent.CompletionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText

class DesktopPlatformTest {
    @TempDir lateinit var home: Path

    @Test fun foldersHonorOverridesAndLocalizedDownloads() {
        fun dirs(os: DesktopPlatform, vararg env: Pair<String,String>) = PlatformDirectories(os, home, mapOf(*env))
        assertEquals(home.resolve("Library/Application Support/APK Shelf"), dirs(MAC).data)
        assertEquals(home.resolve("local/APK Shelf"), dirs(WINDOWS, "LOCALAPPDATA" to home.resolve("local").toString()).data)
        assertEquals(home.resolve(".local/share/apk-shelf"), dirs(LINUX, "XDG_DATA_HOME" to "relative").data)
        assertEquals(home.resolve("data/apk-shelf"), dirs(LINUX, "XDG_DATA_HOME" to home.resolve("data").toString()).data)
        for (os in DesktopPlatform.entries) assertEquals(home, dirs(os, "APK_SHELF_HOME" to home.toString()).data)
        val config = home.resolve("config").createDirectory()
        val linux = dirs(LINUX, "XDG_CONFIG_HOME" to config.toString())
        val fallback = home.resolve("Downloads").createDirectory()
        val localized = home.resolve("Mes téléchargements").createDirectory()
        val file = config.resolve("user-dirs.dirs")
        file.writeText($$"XDG_DOWNLOAD_DIR=\"$HOME/Mes téléchargements\" # custom")
        assertEquals(localized, linux.downloads())
        file.writeText("XDG_DOWNLOAD_DIR=\"$(false)\"")
        assertEquals(fallback, linux.downloads())
    }

    @Test fun discoversNativeAdbAndChecksExecutePermission() {
        val sdk = home.resolve("Android SDK")
        val tools = sdk.resolve("platform-tools").createDirectories()
        for (os in DesktopPlatform.entries) {
            val dirs = PlatformDirectories(os, home, mapOf("ANDROID_HOME" to sdk.toString()))
            val adb = tools.resolve(os.adbName).apply { writeText("test") }
            if (DesktopPlatform.current != WINDOWS && os != WINDOWS) {
                adb.toFile().setExecutable(false, false)
                assertFalse(dirs.validAdb(adb))
            }
            adb.toFile().setExecutable(true)
            assertTrue(dirs.validAdb(adb))
            assertEquals(adb.toString(), dirs.adb())
            assertFalse(dirs.validAdb(tools.resolve("other").apply { writeText("test") }))
        }
    }

    private open class FakeVault : KeyVault {
        val keys = mutableMapOf<String,ByteArray>()
        override fun available() = true
        override fun put(id: String, key: ByteArray) { keys[id] = key.copyOf() }
        override fun get(id: String) = keys.getValue(id).copyOf()
        override fun remove(id: String) { keys.remove(id)!!.fill(0) }
    }
    private val session = AuthenticatedSession(
        email = "test@example.invalid", authToken = "temporary-test-token", aasToken = null,
        device = DeviceRegistry.default, locale = Locale.US, gsfId = "test-device",
        deviceConfigToken = "config", checkinConsistencyToken = "checkin"
    )

    @Test fun vaultProtectionAuthenticatesAndRollsBackFailedWrites() {
        val vault = FakeVault()
        val storage = SecureStorage { vault }
        val profiles = Profiles(home, LINUX, storage)
        val encoded = profiles.saveProtected("Demo", session).encoded
        assertFalse(encoded.decodeToString().contains(session.authToken))
        profiles.setStartup("Demo")
        val reopened = Profiles(home, LINUX, storage)
        assertEquals(session.authToken, reopened.readProtected(reopened.startupName()!!).authToken)
        assertThrows(IllegalStateException::class.java) { storage.remove("Swapped", encoded) }
        val damaged = encoded.copyOf().apply { this[lastIndex] = this[lastIndex].inc() }
        assertThrows(IllegalStateException::class.java) { storage.open("Demo", damaged) }
        val plain = storage.open("Demo", encoded)
        val renewed = storage.update("Demo", encoded, plain)
        assertFalse(renewed.contentEquals(encoded))
        assertArrayEquals(plain, storage.open("Demo", renewed))
        assertThrows(IllegalStateException::class.java) { storage.create("Other", plain) { error("Disk full") } }
        assertEquals(1, vault.keys.size)
        reopened.remove("Demo")
        assertNull(profiles.startupName())
        assertTrue(vault.keys.isEmpty())
    }

    @Test fun passwordProtectionWorksAcrossDesktopsWithoutNativeLibraries() {
        val unavailable = SecureStorage { throw UnsatisfiedLinkError() }
        val profiles = Profiles(home, LINUX, unavailable)
        assertFalse(profiles.systemAvailable())
        assertThrows(IllegalStateException::class.java) { profiles.saveProtected("Test", session) }
        assertTrue(profiles.names().isEmpty())
        profiles.save("Test", "test-only".toCharArray(), session)
        for (os in DesktopPlatform.entries) {
            val other = Profiles(home, os, unavailable)
            assertFalse(other.canStart("Test"))
            assertEquals(session.email, other.read("Test", "test-only".toCharArray()).email)
        }
    }

    @Test fun lockedOrInaccessibleKeyringNeverCreatesAnUnprotectedProfile() {
        var unlocked = false
        var readable = true
        val vault = object : FakeVault() {
            override fun available() = unlocked
            override fun get(id: String): ByteArray {
                check(readable)
                return super.get(id)
            }
        }
        val profiles = Profiles(home, LINUX, SecureStorage { vault })
        assertFalse(profiles.systemAvailable())
        assertNull(profiles.trySaveProtected("Locked", session))
        assertTrue(vault.keys.isEmpty())
        unlocked = true
        assertTrue(profiles.systemAvailable())
        readable = false
        assertNull(profiles.trySaveProtected("Unreadable", session))
        assertTrue(profiles.names().isEmpty())
        assertTrue(vault.keys.isEmpty())
        readable = true
        assertNotNull(profiles.trySaveProtected("Saved", session))
        profiles.setStartup("Saved")
        assertThrows(IllegalArgumentException::class.java) { profiles.trySaveProtected("Saved", session) }
        assertThrows(IllegalArgumentException::class.java) { profiles.trySaveProtected("../bad", session) }
        readable = false
        assertThrows(VaultUnavailable::class.java) { profiles.remove("Saved") }
        assertEquals("Saved", profiles.startupName())
        readable = true
        assertEquals(session.email, profiles.readProtected("Saved").email)
    }

    @Test fun timeoutDoesNotWaitForBlockedProviderAndLateKeyIsWiped() {
        val call = VaultCall()
        val signalled = CountDownLatch(1)
        val release = CountDownLatch(1)
        val disposed = CountDownLatch(1)
        val late = ByteArray(32) { 1 }
        try {
            val error = assertThrows(CompletionException::class.java) {
                call.run<ByteArray>(400, discard = { it.fill(0); disposed.countDown() }) {
                    call.cancellable({ signalled.countDown() }) {
                        check(release.await(10, TimeUnit.SECONDS))
                        late
                    }
                }
            }
            assertInstanceOf(TimeoutException::class.java, error.cause)
            assertTrue(signalled.await(2, TimeUnit.SECONDS))
            assertEquals("responsive", VaultCall().run(2000) { "responsive" })
        } finally { release.countDown() }
        assertTrue(disposed.await(2, TimeUnit.SECONDS))
        assertArrayEquals(ByteArray(32), late)
    }

    @Test @EnabledOnOs(OS.MAC, OS.LINUX)
    @EnabledIfEnvironmentVariable(named = "APK_SHELF_NATIVE_TESTS", matches = "true")
    fun nativeVaultRoundTrip() {
        val profiles = Profiles(home)
        assertTrue(profiles.systemAvailable())
        profiles.saveProtected("Scratch", session)
        try { assertEquals(session.email, Profiles(home).readProtected("Scratch").email) }
        finally { profiles.remove("Scratch") }
        if (DesktopPlatform.current == MAC) assertTrue(MacFolders.downloads()!!.isAbsolute)
    }
}
