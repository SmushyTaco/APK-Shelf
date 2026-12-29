package com.smushytaco.apkshelf.cli

import com.smushytaco.apkshelf.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
import okio.source
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.time.Duration.Companion.milliseconds

class CliTest {
    @TempDir lateinit var root: Path
    private val bytes = ByteArrayOutputStream()
    private val stream = PrintStream(bytes, true, Charsets.UTF_8)
    private val environment = mutableMapOf<String, String>()

    private fun run(vararg args: String, code: Int = 0): JsonArray {
        bytes.reset()
        val result = Cli(root, stream, stream, environment::get).execute(arrayOf("--json", *args))
        val text = bytes.toString(Charsets.UTF_8)
        val doc = Json.parseToJsonElement(text).jsonObject
        assertEquals(code, result, text)
        assertEquals(result, doc.getValue("code").jsonPrimitive.int)
        assertEquals(code == 0, doc.getValue("ok").jsonPrimitive.boolean)
        return doc.getValue("data").jsonArray
    }

    @Test fun helpAndCompletionUseSameCommandsAcrossLanguages() {
        try {
            for (locale in I18n.supported) {
                val tag = locale.toLanguageTag()
                I18n.select(tag)
                val help = Arguments(emptyArray()).manual()
                for (command in commands.keys) assertTrue(help.contains("apk-shelf $command"))
                val releases = tr("shelf.releases")
                I18n.select("en")
                assertTrue(run("help", "list", "--lang", tag).toString().contains(releases), tag)
            }
            for (shell in listOf("bash", "fish", "powershell", "zsh")) {
                val text = run("completion", shell).toString()
                commands.keys.forEach { assertTrue(it in text) }
                assertTrue("device-profile" in text)
            }
        } finally { I18n.select(null) }
    }

    @Test fun optionsValidationAndNoninteractiveAuthenticationDoNotLeakSecrets() {
        run("session", "--sign-in", "aas", code = 2)
        run("session", "--sign-in", "access", code = 2)
        run("share", "id", "--seconds", "4", "--forever", code = 2)
        run("list", "--sort", "fake", code = 2)
        run("list", "--descending", code = 2)
        run("queue", "../fake", code = 2)
        run("queue", "test", "add", "../../test", code = 2)
        run("nonsense", code = 2)
        run("list", "--type", "foo", code = 2)
        run("export", "id", "dir", "--zip", "--apkm", code = 2)
        run("--profile", "x", "session", "--guest", code = 2)
        run("session", "--profile", "unknown", code = 3)
        run("download", "--interactive", "example", code = 2)
        run("download", "app", "--version-code", "2100000001", code = 2)
        run("updates", "--guest", "--device", "px_tablet", code = 3)
        run("updates", "--guest")
        run("remove", "id", code = 2)
        run("settings", "--jobs", "9", code = 2)
        run("profile-delete", "name", code = 2)
        run("startup", "--off")
        environment["APK_SHELF_AAS_TOKEN"] = "SECRET-PLACEHOLDER"
        run("session", code = 4)
        assertFalse(bytes.toString().contains("SECRET-PLACEHOLDER"))
        val session = run("session", "--guest", "--device-profile", "px_tablet", "--languages", "en-US,fr-FR")
        assertTrue(session.toString().contains("fr-FR"))
        assertFalse(session.toString().contains("SECRET-PLACEHOLDER"))
    }

    @Test fun settingsApplyAcrossInvocationsAndQrWritesPng() {
        try {
            val dir = root.resolve("new shelf").createDirectories()
            run("settings", "--shelf", dir.toString(), "--exports", dir.toString(), "--jobs", "3", "--display-language", "es")
            assertEquals(Settings(dir, dir, 3, null, "es"), Settings.load(root))
            run("list")
            assertTrue(dir.resolve("shelf.sqlite").isRegularFile())
            run("settings", "--reset")
            assertEquals(Settings(), Settings.load(root))
            val png = root.resolve("qr.png")
            run("qr", "https://example.org", png.toString())
            assertTrue(javax.imageio.ImageIO.read(png.toFile()).width > 50)
            run("qr", "replacement", png.toString(), code = 6)
        } finally { I18n.select(null) }
    }

    @Test fun clipboardIsExplicitAndUsesPlainValues() {
        val copied = mutableListOf<String>()
        val cli = Cli(root, stream, stream, environment::get) { copied.add(it) }
        assertEquals(0, cli.execute(arrayOf("play-devices", "--query", "px_9a")))
        assertTrue(copied.isEmpty())
        assertEquals(0, cli.execute(arrayOf("play-devices", "--query", "px_9a", "--copy", "id")))
        assertEquals(listOf("px_9a"), copied)
        assertEquals(8, cli.execute(arrayOf("play-devices", "--query", "px_9a", "--copy", "missing")))
        assertEquals(1, copied.size)
    }

    @Test fun archiveCommandsCanBeCancelledBeforeOpeningTheSource() = runTest {
        val dispatchers = AppDispatchers(io = StandardTestDispatcher(testScheduler))
        val source = root.resolve("invalid.apk").apply { writeText("not an archive") }
        val destination = root.resolve("extracted")
        val commands = listOf(
            arrayOf("contents", source.toString()),
            arrayOf("extract", source.toString(), destination.toString())
        )
        for (args in commands) {
            val invocation = Invocation(Arguments(args), Output(stream, stream, false), root, Settings(), { null },
                dispatchers = dispatchers)
            // Opening the invalid ZIP before the dispatcher runs would fail this command.
            val job = launch(start = CoroutineStart.UNDISPATCHED) { invocation.run() }
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
        }
        assertFalse(destination.exists())
    }

    @Test fun artworkRequestAndBodyReadRunOffTheCallingThread() = runBlocking {
        val caller = Thread.currentThread()
        val bytes = byteArrayOf(1, 2, 3)
        val stream = object : ByteArrayInputStream(bytes) {
            var closed = false
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                assertNotSame(caller, Thread.currentThread())
                return super.read(buffer, offset, length)
            }
            override fun close() {
                closed = true
                super.close()
            }
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            assertNotSame(caller, Thread.currentThread())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(stream.source().buffer().asResponseBody()).build()
        }.build()
        assertArrayEquals(bytes, client.fetchArtwork("https://example.invalid/icon.png", AppDispatchers().io))
        assertTrue(stream.closed)
    }

    @Test fun artworkCanBeCancelledBeforeTheScheduledRequestStarts() = runTest {
        val dispatchers = AppDispatchers(StandardTestDispatcher(testScheduler), StandardTestDispatcher(testScheduler))
        val url = "https://example.invalid/icon.png"
        val path = root.resolve("icon.png")
        val data = qrPng("APK Shelf")
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(data.toResponseBody()).build()
        }.build()
        // Enter saveArtwork immediately, then cancel while its I/O is still queued.
        val pending = launch(start = CoroutineStart.UNDISPATCHED) { client.saveArtwork(url, path, dispatchers) }
        pending.cancelAndJoin()
        assertEquals(0, requests)
        assertFalse(path.exists())

        val size = client.saveArtwork(url, path, dispatchers)
        assertEquals(1, requests)
        assertEquals(size.toLong(), path.fileSize())
        assertArrayEquals(artworkPng(data), path.readBytes())
    }

    @Test fun terminalQrAndImageEncoding() {
        val data = qrPng("APK Shelf")
        val qr = terminalQr(data)
        assertTrue(qr.lines().size > 10)
        assertTrue(qr.any { it in "▀▄█" })
        assertEquals(javax.imageio.ImageIO.read(data.inputStream()).width,
            javax.imageio.ImageIO.read(artworkPng(data).inputStream()).width)
        assertThrows(IllegalStateException::class.java) { artworkPng(byteArrayOf(1, 2)) }
    }

    @Test fun shellIntegrationIsIdempotentAndKeepsOtherSettings() {
        for ([shell, file] in listOf("bash" to ".bashrc", "zsh" to ".zshrc", "fish" to ".config/fish/conf.d/apk-shelf.fish")) {
            val config = root.resolve(file)
            if (shell != "fish") config.writeText("export EXAMPLE=1")
            shellPath(root, shell, false)
            val contents = config.readText()
            shellPath(root, shell, false)
            assertEquals(contents, config.readText())
            shellPath(root, shell, true)
            shellPath(root, shell, true)
            if (shell == "fish") assertFalse(config.exists()) else assertEquals("export EXAMPLE=1", config.readText())
        }
        val link = root.resolve("apk-shelf")
        link.writeText("another command")
        assertThrows(Failure::class.java) { userLink(root.resolve("target"), link, true) }
        assertEquals("another command", link.readText())
    }

    @Test fun queueClientDefersPublicationAndCleansUpOnCancellation() = runTest {
        val io = StandardTestDispatcher(testScheduler)
        QueueMailbox("test", io, root).use { server ->
            val directory = root.resolve("queue-test")
            val inbox = directory.resolve(directory.resolve("active").readText())
            val client = launch(start = CoroutineStart.UNDISPATCHED) { sendQueue(root, "test", "status", io) }
            assertTrue(inbox.listDirectoryEntries().isEmpty())
            assertNotNull(server.receive())
            client.cancelAndJoin()
            assertTrue(inbox.listDirectoryEntries().isEmpty())
        }
    }

    @Test fun secondClientCanAddInspectAndDrainTheSameQueue() = runTest {
        withTimeout(10000.milliseconds) {
            val directory = root.resolve("control")
            val output = Output(stream, stream, true)
            val io = StandardTestDispatcher(testScheduler)
            QueueMailbox("test", io, directory).use { server ->
                val job = launch {
                    runQueue(emptyList(), 1, 0, null, output, server, { pkg, code, _ -> "$pkg-$code" }) { i, _, commit ->
                        commit()
                        TextResult(i.toString())
                    }
                }
                val item = sendQueue(directory, "test", "add org.example 101", io).items.single()
                assertEquals("org.example-101", item.label)
                assertEquals("saved", sendQueue(directory, "test", "status", io).items.single().state)
                assertTrue(sendQueue(directory, "test", "clear", io).items.isEmpty())
                sendQueue(directory, "test", "quit", io)
                job.join()
                assertEquals(0, output.finish("download"))
            }
            assertFalse(directory.resolve("queue-test/active").exists())
        }
    }

    @Test fun searchFollowsOnlyRequestedPages() = runBlocking {
        var count = 0
        fun page(): SearchPage {
            count++
            return SearchPage(emptyList(), if (count == 4) null else ({ page() }))
        }
        val seen = mutableListOf<Int>()
        pages(page(), 2, 2) { index, _ -> seen.add(index) }
        assertEquals(listOf(2, 3), seen)
        assertEquals(3, count)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun unattendedQueueRetriesOnlyBeforeImport() = runTest {
        val attempts = IntArray(2)
        val output = Output(stream, stream, true)
        runQueue(listOf("transient", "import"), 1, 1, null, output) { i, _, commit ->
            attempts[i]++
            if (i == 0 && attempts[i] == 1) error("first request failed")
            commit()
            if (i == 1) error("import failed")
            TextResult(i.toString())
        }
        assertEquals(8, output.finish("download"))
        assertArrayEquals(intArrayOf(2, 1), attempts)
        assertEquals(500L, testScheduler.currentTime)
    }

    @Test fun scriptedQueuePausesResumesCancelsAndRetries() = runTest {
        withTimeout(5000.milliseconds) {
            val input = Channel<String>(Channel.UNLIMITED)
            val output = Output(stream, stream, true)
            val attempts = IntArray(3)
            val begin = CompletableDeferred<Unit>()
            val proceed = CompletableDeferred<Unit>()
            val job = launch {
                runQueue(listOf("a", "b", "c"), 1, 0, input, output) { i, control, commit ->
                    attempts[i]++
                    if (i == 0) {
                        begin.complete(Unit)
                        proceed.await()
                        control.checkpoint()
                    }
                    if (i == 1 && attempts[i] == 1) error("temporary")
                    commit()
                    TextResult(i.toString())
                }
            }
            begin.await()
            input.send("pause 1")
            input.send("cancel 3")
            yield()
            proceed.complete(Unit)
            while (attempts[1] == 0) yield()
            input.send("status")
            input.send("retry 2")
            input.send("resume 1")
            input.send("clear")
            input.close()
            job.join()
            assertArrayEquals(intArrayOf(1, 2, 0), attempts)
            assertEquals(8, output.finish("download"))
            assertEquals(2, Json.parseToJsonElement(bytes.toString()).jsonObject.getValue("data").jsonArray.size)
        }
    }
}
