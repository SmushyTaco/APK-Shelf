package com.smushytaco.apkshelf

import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.session.AuthenticatedSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.*
import kotlin.io.path.readBytes

class PlayDeviceTest {
    @TempDir lateinit var temp: Path
    private val tablet = "px_tablet"
    private val session = AuthenticatedSession(
        email = "test@example.invalid", authToken = "test-access", aasToken = "test-renewal",
        device = DeviceRegistry.default, locale = Locale.CANADA_FRENCH, gsfId = "test-id",
        deviceConfigToken = "test-config", checkinConsistencyToken = "test-checkin"
    )

    private fun signedIn(saved: SavedProfile? = null, value: AuthenticatedSession = session) =
        PlayStore(value.device.id, value.locale).apply {
            useSession(value)
            savedProfile = saved
        }

    // Simulate a successful check-in without a real account or network traffic.
    private fun checkedIn(store: PlayStore, previous: AuthenticatedSession) =
        previous.copy(device = requireNotNull(DeviceRegistry.byId(store.profile)), gsfId = "new-checkin")

    @Test fun namesCoverTheBundledProfilesAndKeepTheirIds() {
        assertEquals(DeviceRegistry.available().map { it.id }.sorted(), playDevices.map { it.id }.sorted())
        assertEquals(playDevices.map { it.name }.sortedWith(String.CASE_INSENSITIVE_ORDER), playDevices.map { it.name })
        assertTrue(playDevices.all { it.name.isNotBlank() && '_' !in it.name && it.toString() == "${it.name} (${it.id})" })
        assertEquals("Google Pixel 9a (px_9a)", playDevice(PlayStore().profile).toString())
        assertEquals("Samsung Galaxy S25 Ultra (sm_s25u)", playDevice("sm_s25u").toString())
        assertEquals("POCO F1 (poco_f1)", playDevice("poco_f1").toString())
    }

    @Test fun deviceSearchUsesNamesAndIdsWithoutChangingTheAvailableChoices() {
        val samsung = playDevice("sm_s25u")
        for (query in listOf("Samsung", "GALAXY", "s25", " sm_s25u ", "Galaxy Ultra", "sm-s25u")) {
            assertTrue(samsung in searchDevices(playDevices, query))
        }
        assertEquals(listOf(samsung), searchDevices(playDevices, "SM_S25U"))
        assertEquals(playDevices, searchDevices(playDevices, "   "))
        assertTrue(searchDevices(playDevices, "not a real phone").isEmpty())
        val shelf = listOf("All devices", "Unknown", samsung.toString())
        assertEquals(listOf("Unknown"), searchDevices(shelf, "unknown"))
        assertTrue(searchDevices(shelf, "pixel").isEmpty())
    }

    @Test fun guestAndSameDeviceNeedNoSignInOrStorage() = runBlocking {
        val profiles = Profiles(temp)
        val guest = PlayStore(locale = Locale.JAPAN)
        val next = profiles.switchDevice(guest, tablet) { _, _ -> error("Unexpected sign-in") }
        assertEquals(tablet, next.profile)
        assertEquals(Locale.JAPAN, next.locale)
        assertNull(next.session)
        val current = signedIn()
        assertSame(current, profiles.switchDevice(current, current.profile) { _, _ -> error("Unexpected check-in") })
        assertTrue(profiles.names().isEmpty())
    }

    @Test fun unsavedAccessOnlySessionRemainsTemporary() = runBlocking {
        val profiles = Profiles(temp)
        val first = signedIn(value = session.copy(aasToken = null))
        val next = profiles.switchDevice(first, tablet, establish = ::checkedIn)
        assertNull(next.session?.aasToken)
        assertEquals("new-checkin", next.session?.gsfId)
        assertEquals(session.locale, next.locale)
        assertTrue(profiles.names().isEmpty())
    }

    @Test fun passwordProfileSwitchRequiresItsOriginalPasswordAndKeepsTheSameName() = runBlocking {
        val profiles = Profiles(temp)
        val key = "local password".toCharArray()
        val active = signedIn(profiles.save("Travel", key, session))
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { profiles.switchDevice(active, tablet, "wrong".toCharArray()) { _, _ -> error("Unexpected login") } }
        }
        assertEquals(session.device.id, profiles.read("Travel", key).device.id)
        val next = profiles.switchDevice(active, tablet, key, ::checkedIn)
        assertEquals(tablet, next.profile)
        assertEquals(tablet, profiles.read("Travel", key).device.id)
        assertEquals(session.device.id, active.profile)
        assertFalse(profiles.isWindows("Travel"))
        assertEquals(listOf("Travel"), profiles.names())
        assertNull(profiles.startupName())
        profiles.switchDevice(next, "sm_s25u", key, ::checkedIn)
        assertEquals("sm_s25u", profiles.read("Travel", key).device.id)
    }

    @Test @EnabledOnOs(OS.WINDOWS)
    fun startupAndOtherProfilesSurviveDeviceChanges() = runBlocking {
        val profiles = Profiles(temp)
        profiles.saveWindows("Other", session)
        val current = signedIn(profiles.saveWindows("Main", session))
        profiles.setStartup("Main")
        val switched = profiles.switchDevice(current, tablet, establish = ::checkedIn)
        assertEquals("Main", switched.savedProfile?.name)
        assertEquals("Main", profiles.startupName())
        assertEquals(tablet, Profiles(temp).readWindows("Main").device.id)
        assertEquals(session.device.id, profiles.readWindows("Other").device.id)
        assertEquals(session.aasToken, switched.session?.aasToken)
    }

    @Test fun additionalLanguagesPersistAndStayWithTheAccountDuringDeviceSwitches() = runBlocking {
        val profiles = Profiles(temp)
        val key = "local password".toCharArray()
        val active = signedIn(profiles.save("Travel", key, session))
        val languages = parseLanguages("fr-CA, en-US,es-MX,en-us")
        val requested = active.target.copy(languages = languages)
        val multi = profiles.switchTarget(active, requested, key)
        assertEquals("fr-CA,en-US,es-MX", multi.target.tags)
        assertEquals(session.gsfId, multi.session?.gsfId)
        val next = profiles.switchDevice(multi, tablet, key, ::checkedIn)
        (val device, val locale, val additionalLocales) = profiles.read("Travel", key)
        assertEquals(languages, next.target.languages)
        assertEquals(languages, listOf(locale) + additionalLocales)
        assertEquals(tablet, device.id)
        assertNotEquals(DownloadKey("example", 17L, active.target), DownloadKey("example", 17L, requested))
        assertNotEquals(DownloadKey("example", 17L, requested), DownloadKey("example", 17L, next.target))
    }

    @Test fun languageOptionsAreSearchableByTagNameOrCountry() {
        assertEquals("English — United States (en-US)", languageLabel(Locale.US))
        assertEquals(Locale.US, searchLanguages("EN_us", emptyList()).first().locale)
        assertTrue(searchLanguages("United States", emptyList()).any { it.locale == Locale.US })
        assertTrue(searchLanguages("French", emptyList()).any { it.locale == Locale.FRANCE })
        assertTrue(searchLanguages("fr-FR", listOf(Locale.FRANCE)).none { it.locale == Locale.FRANCE })
        assertTrue(searchLanguages("日本語", emptyList()).any { it.locale == Locale.JAPAN })
    }

    @Test fun unsuccessfulChangesLeaveBothSessionAndFileAlone() {
        val profiles = Profiles(temp)
        val key = "local password".toCharArray()
        val active = signedIn(profiles.save("Travel", key, session))
        val file = temp.resolve("profiles/profile-Travel.shelf")
        val original = file.readBytes()
        assertThrows(IllegalStateException::class.java) {
            runBlocking { profiles.switchDevice(active, tablet, key) { _, _ -> error("Rejected") } }
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { profiles.switchDevice(active, tablet, key) { _, _ -> throw CancellationException() } }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { profiles.switchDevice(active, tablet, key) { _, old -> old } }
        }
        assertSame(session, active.session)
        assertArrayEquals(original, file.readBytes())
        profiles.remove("Travel")
        profiles.save("Travel", key, session.copy(email = "other@example.invalid"))
        assertThrows(IllegalStateException::class.java) {
            runBlocking { profiles.switchDevice(active, tablet, key, ::checkedIn) }
        }
        assertEquals("other@example.invalid", profiles.read("Travel", key).email)
    }
}
