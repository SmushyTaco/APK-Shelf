package com.smushytaco.apkshelf.cli

import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.session.AuthenticatedSession
import com.smushytaco.apkshelf.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Path
import java.util.*
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.milliseconds

class ShellTest {
    @TempDir lateinit var root: Path
    private val bytes = ByteArrayOutputStream()
    private val stream = PrintStream(bytes, true, Charsets.UTF_8)

    @Test fun quotingPreservesWhitespaceEmptyArgumentsAndBackslashes() {
        assertEquals(listOf("import", "C:\\My Folder\\", "\\\\host\\folder", "", "a\"b"),
            splitCommand("import \"C:\\My Folder\\\" \\\\host\\folder '' \"a\"\"b\"").toList())
        assertThrows(Failure::class.java) { splitCommand("list 'open") }
    }

    @Test fun jsonLinesReuseTargetsAndRecoverAfterInvalidInput() {
        val lines = """
            session --guest --device-profile px_tablet --languages fr-FR,en-US
            session
            shell
            session --languages es
            'bad
            stats
            exit
            profiles
        """.trimIndent()
        val cli = Cli(root, stream, stream, { null }, lines.reader().buffered())
        assertEquals(2, cli.execute(arrayOf("--json", "shell")))
        val replies = bytes.toString(Charsets.UTF_8).trim().lines().map { Json.parseToJsonElement(it).jsonObject }
        assertEquals(listOf(0, 0, 2, 0, 2, 0), replies.map { it.getValue("code").jsonPrimitive.int })
        fun row(i: Int) = replies[i].getValue("data").jsonArray.single().jsonObject
        assertEquals(row(0), row(1))
        assertEquals(setOf("signedIn", "profile", "email", "target"), row(0).keys)
        assertEquals(JsonNull, row(0)["email"])
        assertEquals(JsonPrimitive("px_tablet"), row(3).getValue("target").jsonObject["device"])
        assertEquals(JsonArray(listOf(JsonPrimitive("es"))), row(3).getValue("target").jsonObject["languages"])
        assertEquals(JsonPrimitive(0), row(5)["applications"])
    }

    @Test fun remoteQueueExitLeavesNextLineForShell() = runBlocking {
        withTimeout(10_000.milliseconds) {
            val reader = java.io.PipedReader()
            val writer = java.io.PipedWriter(reader)
            val shell = ShellState(Arguments(arrayOf("shell")), reader.buffered())
            val pending = shell.queueLine()
            val io = AppDispatchers().io
            QueueMailbox("test", io, root).use { server ->
                val job = launch {
                    runQueue(emptyList(), 1, 0, null, Output(stream, stream, false), server,
                        queueShell = shell) { _, _, _ -> error("No downloads expected") }
                }
                sendQueue(root, "test", "quit", io)
                job.join()
            }
            assertSame(pending, shell.queueLine())
            writer.use { it.write("stats\nexit\n") }
            assertEquals("stats", shell.read(""))
            assertEquals("exit", shell.read(""))
            reader.close()
        }
    }

    @Test fun unsavedAccountAndUpdateCacheStayInTheirOwnShelf() = runBlocking {
        val state = ShellState(Arguments(arrayOf("shell")), null)
        state.bind(root)
        val store = PlayStore(DeviceRegistry.default.id, Locale.US).apply {
            useSession(AuthenticatedSession(email = "user@example.invalid", authToken = "private-token",
                aasToken = "private-token", device = DeviceRegistry.default, locale = Locale.US,
                gsfId = "test", deviceConfigToken = "test", checkinConsistencyToken = "test"))
        }
        state.store = store
        val cached = LastCheck(store, UpdateReport(emptyList(), emptyList(), emptyMap()))
        state.lastCheck = cached
        suspend fun run(vararg args: String) {
            val output = Output(stream, stream, true)
            Invocation(Arguments(arrayOf("--json", *args)), output, root, Settings(), { null }, state).run()
            assertEquals(0, output.finish(args.first()))
        }
        run("session")
        assertTrue(bytes.toString().contains("user@example.invalid"))
        assertFalse(bytes.toString().contains("private-token"))
        run("list", "--updates", "available")
        assertSame(cached, state.lastCheck)
        run("list", "--updates", "unknown", "--refresh")
        assertNotSame(cached, state.lastCheck)
        assertSame(store, state.store)
        run("session", "--guest")
        assertNull(state.store?.email)
        assertNull(state.lastCheck)
        state.bind(root.resolve("another"))
        assertNull(state.store)
    }

    @Test fun missingConfiguredLibraryDoesNotGetRecreatedOrSilentlyReplaced() {
        val missing = root.resolve("offline").createDirectory()
        Settings(shelf = missing).save(root)
        missing.deleteExisting()
        val cli = Cli(root, stream, stream, { null })
        assertEquals(6, cli.execute(arrayOf("--json", "stats")))
        assertFalse(missing.exists())
        assertFalse(root.resolve("shelf.sqlite").exists())
        assertEquals(0, cli.execute(arrayOf("--home", root.toString(), "stats")))
        assertEquals(missing, Settings.load(root).shelf)
    }

    @Test fun localizedOutputPreservesMachineValuesAndDoesNotEchoServiceErrors() {
        try {
            for (locale in I18n.supported) {
                I18n.select(locale.toLanguageTag())
                assertEquals(tr("cli.yes"), human(JsonPrimitive(true)))
                assertEquals(tr("cli.active"), human(JsonPrimitive("active"), "state"))
                assertEquals(tr("cli.removed"), human(JsonPrimitive("removed"), "status"))
                assertEquals(JsonPrimitive("active"), QueueItem(1, "test", "active").columns()["state"])
                assertEquals(tr("cli.timeout"), downloadReason(java.net.SocketTimeoutException(), false))
                assertEquals("HTTP 403", downloadReason(TransferFailure("HTTP 403"), false))
                assertFalse(downloadReason(IllegalStateException("private-token"), false).contains("private-token"))
            }
        } finally { I18n.select(null) }
    }
}
