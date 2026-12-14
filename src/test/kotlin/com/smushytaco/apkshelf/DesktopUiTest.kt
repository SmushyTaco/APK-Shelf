package com.smushytaco.apkshelf

import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.session.AuthenticatedSession
import com.smushytaco.apkshelf.platform.DesktopPlatform
import com.smushytaco.apkshelf.platform.KeyVault
import com.smushytaco.apkshelf.platform.SecureStorage
import javafx.application.Platform
import javafx.scene.control.*
import javafx.scene.input.KeyCode
import javafx.scene.input.KeyCodeCombination
import javafx.scene.input.KeyCombination.SHORTCUT_DOWN
import javafx.stage.Stage
import javafx.stage.Window
import kotlinx.coroutines.*
import kotlinx.coroutines.javafx.JavaFx
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.util.*
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.time.Duration.Companion.milliseconds

@EnabledIfEnvironmentVariable(named = "APK_SHELF_UI_TESTS", matches = "true")
class DesktopUiTest {
    @Test fun launchSwitchLanguagesAndUseNativeShortcuts() {
        check(Settings.home.name.startsWith("ui-smoke-") && Settings.home.listDirectoryEntries().isEmpty())
        Platform.startup { Platform.setImplicitExit(false) }
        try {
            runBlocking { withTimeout(90_000.milliseconds) { withContext(Dispatchers.JavaFx) { smokeTest() } } }
        } finally { Platform.exit() }
    }

    private suspend fun smokeTest() {
        val app = ShelfApp()
        val stage = Stage()
        try {
            app.start(stage)
            assertTrue(stage.isShowing)
            assertTrue(stage.icons.isNotEmpty())
            val scene = stage.scene
            fun shortcut(code: KeyCode) = scene.accelerators.getValue(KeyCodeCombination(code, SHORTCUT_DOWN)).run()
            while (app.restoring.get() || scene.root.lookup(".nav").isDisabled) delay(30.milliseconds)
            for (language in I18n.supported) {
                app.settings = app.settings.copy(displayLanguage = language.toLanguageTag())
                app.applyLanguage()
                assertEquals(I18n.orientation, scene.nodeOrientation)
                val nav = scene.root.lookupAll(".nav").filterIsInstance<Button>()
                assertEquals(5, nav.size)
                assertTrue(nav.any { it.text == tr("nav.settings") })
            }
            for (tag in listOf("ar", "en")) {
                app.settings = app.settings.copy(displayLanguage = tag)
                app.applyLanguage()
                shortcut(KeyCode.COMMA)
                scene.root.applyCss()
                scene.root.layout()
                shortcut(KeyCode.DIGIT2)
                scene.root.applyCss()
                scene.root.layout()
                shortcut(KeyCode.F)
                assertNotNull(scene.root.lookup("#page-search"))
                assertSame(scene.root.lookup("#page-search"), scene.focusOwner)
            }
            withTimeout(15_000.milliseconds) { checkPasswordRetry(app) }
        } finally {
            app.stop()
            stage.close()
            I18n.select(null)
        }
    }
    private suspend fun checkPasswordRetry(app: ShelfApp) {
        val vault = object : KeyVault {
            override fun available() = true
            override fun put(id: String, key: ByteArray) = error("Access denied")
            override fun get(id: String): ByteArray = error("No key")
            override fun remove(id: String) = error("No key")
        }
        val profiles = Profiles(Settings.home, DesktopPlatform.LINUX, SecureStorage { vault })
        val session = AuthenticatedSession(
            email = "demo@example.invalid", authToken = "test-only", aasToken = null,
            device = DeviceRegistry.default, locale = Locale.US, gsfId = "test-device",
            deviceConfigToken = "config", checkinConsistencyToken = "checkin"
        )
        app.play = PlayStore(session.device.id, session.locale).apply { useSession(session) }
        suspend fun nextDialog(previous: DialogPane? = null): DialogPane {
            while (true) {
                val pane = Window.getWindows().map { it.scene.root }.filterIsInstance<DialogPane>()
                    .firstOrNull { it !== previous }
                if (pane != null) return pane
                delay(25.milliseconds)
            }
        }
        // Modal dialog actions must run outside the JavaFX animation pulse used by delay().
        suspend fun click(action: () -> Button) {
            val clicked = CompletableDeferred<Unit>()
            Platform.runLater {
                try {
                    val button = action()
                    assertFalse(button.isDisabled)
                    button.fire()
                    clicked.complete(Unit)
                } catch (error: Throwable) {
                    clicked.completeExceptionally(error)
                }
            }
            clicked.await()
        }
        fun DialogPane.nameField() = lookupAll(".text-field").filterIsInstance<TextField>()
            .single { it !is PasswordField }
        fun DialogPane.saveButton() = lookupButton(buttonTypes.single {
            it.buttonData == ButtonBar.ButtonData.OK_DONE
        }) as Button

        for (skip in listOf(true, false)) {
            app.saveProfile(profiles, afterSignIn = true)
            val first = nextDialog()
            click {
                first.nameField().text = "Demo"
                first.saveButton()
            }
            val retry = nextDialog(first)
            assertEquals("Demo", retry.nameField().text)
            assertTrue(retry.saveButton().isDisabled)
            assertTrue((retry.lookup(".radio-button") as RadioButton).isSelected)
            assertNull(retry.lookup(".check-box"))
            assertTrue(profiles.names().isEmpty())
            if (skip) {
                click { retry.lookupButton(retry.buttonTypes.single { it.buttonData.isCancelButton }) as Button }
                assertTrue(profiles.names().isEmpty())
                assertSame(session, app.play.session)
            } else {
                val field = retry.lookup(".password-field") as PasswordField
                assertFalse(field.isDisabled)
                click {
                    field.text = "test-only"
                    retry.saveButton()
                }
                while (app.play.savedProfile == null) delay(25.milliseconds)
                assertTrue(app.play.savedProfile!!.passwordProtected)
                assertNull(profiles.startupName())
                assertEquals(session.email, profiles.read("Demo", "test-only".toCharArray()).email)
            }
        }
    }
}
