package com.smushytaco.apkshelf

import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.session.AuthenticatedSession
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.*
import kotlin.io.path.createDirectory
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

@EnabledOnOs(OS.WINDOWS)
class WindowsProfilesTest {
    @TempDir lateinit var temp: Path
    private val session = AuthenticatedSession(
        email = "test@example.invalid", authToken = "sample-short-token", aasToken = "sample-long-token",
        device = DeviceRegistry.default, locale = Locale.US, gsfId = "sample-device",
        deviceConfigToken = "sample-config", checkinConsistencyToken = "sample-checkin"
    )

    @Test fun windowsProfileSurvivesReopenAndRejectsDamagedOrSwappedData() {
        val profiles = Profiles(temp)
        profiles.saveWindows("Home", session)
        assertTrue(profiles.isWindows("Home"))
        assertNull(profiles.startupName())
        (val aasToken, val device, val locale) = Profiles(temp).readWindows("Home")
        assertEquals(session.aasToken, aasToken)
        assertEquals(session.device.fingerprint, device.fingerprint)
        assertEquals(session.locale, locale)
        assertThrows(IllegalArgumentException::class.java) { profiles.saveWindows("Home", session) }
        val file = temp.resolve("profiles/profile-Home.shelf")
        val data = file.readBytes()
        for (secret in listOf(session.email, session.authToken, session.aasToken!!)) {
            assertFalse(data.decodeToString().contains(secret))
        }
        temp.resolve("profiles/profile-Copy.shelf").writeBytes(data)
        assertThrows(IllegalStateException::class.java) { profiles.readWindows("Copy") }
        data[data.size / 2] = data[data.size / 2].inc()
        file.writeBytes(data)
        assertThrows(IllegalStateException::class.java) { profiles.readWindows("Home") }
    }

    @Test fun accessTokenProfilesDoNotGainRenewalCredentials() {
        val profiles = Profiles(temp)
        val direct = session.copy(aasToken = null)
        profiles.saveWindows("Play", direct)
        assertNull(profiles.readWindows("Play").aasToken)
        assertEquals(direct.authToken, profiles.readWindows("Play").authToken)
        profiles.save("Portable", "test-password".toCharArray(), direct)
        (val authToken, val aasToken) = profiles.read("Portable", "test-password".toCharArray())
        assertNull(aasToken)
        assertEquals(direct.authToken, authToken)
    }

    @Test fun cliListsAndManagesDesktopProfilesWithoutExposingSessionData() {
        val profiles = Profiles(temp)
        profiles.saveWindows("Office", session)
        profiles.save("Travel", "example".toCharArray(), session)
        val buffer = java.io.ByteArrayOutputStream()
        val stream = java.io.PrintStream(buffer)
        val cli = com.smushytaco.apkshelf.cli.Cli(temp, stream, stream, env = { null })
        fun invoke(vararg args: String) = cli.execute(arrayOf("--json", *args))
        assertEquals(0, invoke("profiles"))
        assertTrue(buffer.toString().contains("Office"))
        assertEquals(0, invoke("startup", "Office"))
        assertEquals("Office", profiles.startupName())
        assertEquals(4, invoke("startup", "Travel"))
        assertEquals(4, invoke("session", "--profile", "Travel"))
        assertEquals("Office", profiles.startupName())
        assertEquals(2, invoke("profile-delete", "Office"))
        assertEquals(0, invoke("profile-delete", "Office", "Travel", "--yes"))
        assertNull(profiles.startupName())
        assertTrue(profiles.names().isEmpty())
        for (secret in listOf(session.email, session.authToken, session.aasToken!!)) {
            assertFalse(buffer.toString().contains(secret))
        }
    }

    @Test fun onlyWindowsProfilesCanBeUsedAtStartup() {
        val profiles = Profiles(temp)
        profiles.saveWindows("Work", session)
        profiles.saveWindows("Home", session)
        profiles.save("Travel", "unlock".toCharArray(), session)
        assertFalse(profiles.isWindows("Travel"))
        profiles.setStartup("Home")
        assertEquals("Home", Profiles(temp).startupName())
        assertThrows(IllegalArgumentException::class.java) { profiles.setStartup("Travel") }
        assertThrows(IllegalArgumentException::class.java) { profiles.readWindows("Travel") }
        assertEquals("Home", profiles.startupName())
        profiles.setStartup(null)
        assertNull(Profiles(temp).startupName())
        profiles.setStartup("Home")
        profiles.setStartup("Work")
        profiles.remove("Home")
        assertEquals("Work", Profiles(temp).startupName())
        profiles.remove("Work")
        assertNull(Profiles(temp).startupName())
        assertEquals(listOf("Travel"), profiles.names())
        assertEquals(session.email, profiles.read("Travel", "unlock".toCharArray()).email)
    }

    @Test fun invalidStartupNamesCannotEscapeProfiles() {
        temp.resolve("profiles").createDirectory().resolve("startup.txt").writeText("../other")
        assertNull(Profiles(temp).startupName())
    }
}
