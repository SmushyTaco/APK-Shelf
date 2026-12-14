package com.smushytaco.apkshelf

import com.aurora.gplayapi.model.App
import com.smushytaco.apkshelf.platform.DesktopPlatform
import kotlinx.coroutines.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.nio.file.Path
import java.time.Instant
import java.util.*
import java.util.concurrent.Executors
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds

class FeaturesTest {
    @TempDir lateinit var temp: Path

    @Test fun settingsRoundTripAndReset() {
        val config = Settings(temp.resolve("Téléchargements").createDirectory(), temp, 5, temp.resolve(DesktopPlatform.current.adbName).createFile()
            .also { if (DesktopPlatform.current != DesktopPlatform.WINDOWS) check(it.toFile().setExecutable(true)) })
        config.save(temp)
        assertEquals(config, Settings.load(temp))
        assertThrows(IllegalArgumentException::class.java) { config.copy(simultaneous = 9).save(temp) }
        assertThrows(IllegalArgumentException::class.java) { config.copy(exports = temp.resolve("missing")).save(temp) }
        assertEquals(config, Settings.load(temp))
        Settings().save(temp)
        assertEquals(Settings(), Settings.load(temp))
        temp.resolve("settings.properties").writeText("simultaneous=bad\nshelf=relative")
        assertEquals(Settings(), Settings.load(temp))
    }

    @Test fun filtersCombineAndUpdateResultsRespectDeviceAndMissingOffers() {
        val store = PlayStore()
        val first = store.target
        val second = PlayTarget("px_tablet", listOf(java.util.Locale.US))
        val pkg = "example.app"
        val release = Release(UUID.randomUUID().toString(), pkg, 3, "3.0", "Demo", 80, Instant.EPOCH, "",
            listOf("base.apk", "split_fr.apk", "main.3.$pkg.obb"), listOf(first, second), "Studio", 28, 35, setOf("arm64-v8a"))
        val newer = App(packageName = pkg, versionCode = 4)
        val check = LastCheck(store, UpdateReport(emptyList(), emptyList(), mapOf(
            first to mapOf(pkg to newer), second to mapOf(pkg to newer.copy(versionCode = 3)))))
        val filters = ShelfFilters("STUDIO", "arm64-v8a", 28, 35, Installation.SPLIT, UpdateState.AVAILABLE)
        assertEquals(6, filters.count)
        assertTrue(filters.matches(release, check, null))
        assertFalse(filters.matches(release, check, second.deviceId))
        assertTrue(filters.copy(type = Installation.EXPANSION, updates = UpdateState.CURRENT).matches(release, check, second.deviceId))
        assertFalse(filters.copy(type = Installation.SINGLE).matches(release, check, null))
        assertFalse(filters.copy(targetSdk = 34).matches(release, check, null))
        assertFalse(filters.copy(architecture = "").matches(release, check, null))
        assertTrue(ShelfFilters(updates = UpdateState.UNKNOWN).matches(release, null, null))
        val partial = LastCheck(store, UpdateReport(emptyList(), emptyList(), mapOf(second to mapOf(pkg to newer.copy(versionCode = 3)))))
        assertEquals(UpdateState.UNKNOWN, partial.state(release, null))
    }

    @Test fun downloadLimitsResizeAndCancellationReleasesWaiters() = runBlocking {
        val slots = DownloadSlots(1)
        slots.acquire()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { slots.acquire() }
        assertFalse(waiting.isCompleted)
        slots.resize(2)
        withTimeout(3000.milliseconds) { waiting.await() }
        slots.resize(1)
        slots.release()
        val next = async(start = CoroutineStart.UNDISPATCHED) { slots.acquire() }
        assertFalse(next.isCompleted)
        next.cancelAndJoin()
        slots.release()
        withTimeout(3000.milliseconds) { slots.acquire() }
        slots.release()
    }

    @Test fun resumeUsesRangesOrRestartsOnlyCurrentPart() = runBlocking {
        for (ranged in listOf(true, false)) withTimeout(5000.milliseconds) {
            val slots = DownloadSlots(1)
            val path = temp.resolve("file-$ranged")
            val closed = CompletableDeferred<Unit>()
            val samples = mutableListOf<TransferStats>()
            val control = Transfer(slots) { samples.add(it) }
            val calls = mutableListOf<Long>()
            val part = async {
                try {
                    receiveFile(path, 6, 4, 10, true, control, Dispatchers.IO) { offset ->
                        calls.add(offset)
                        when {
                            calls.size == 1 -> FileResponse(200, object : ByteArrayInputStream("abc".toByteArray()) {
                                override fun read(b: ByteArray, off: Int, len: Int): Int {
                                    control.pause()
                                    return super.read(b, off, len)
                                }
                                override fun close() { closed.complete(Unit) }
                            }, 6, null)
                            ranged -> FileResponse(206, "def".byteInputStream(), 3, "bytes 3-5/6")
                            else -> FileResponse(200, "abcdef".byteInputStream(), 6, null)
                        }
                    }
                } finally { control.release() }
            }
            closed.await()
            slots.acquire()
            assertEquals("abc", path.readText())
            assertFalse(part.isCompleted)
            slots.release()
            control.resume()
            assertEquals(6L, part.await())
            assertEquals(listOf(0L, 3L), calls)
            assertEquals("abcdef", path.readText())
            assertEquals(1.0, samples.last().fraction)
        }
    }

    @Test fun cancellationClosesResponseOnInjectedIoDispatcher() = runBlocking {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { io ->
            val worker = withContext(io) { Thread.currentThread() }
            val closedOn = CompletableDeferred<Thread>()
            val body = object : ByteArrayInputStream(byteArrayOf(1)) {
                override fun close() { closedOn.complete(Thread.currentThread()) }
            }
            val task = launch {
                val control = Transfer { cancel() }
                receiveFile(temp.resolve("cancelled"), 1, 0, 1, true, control, io) {
                    assertSame(Thread.currentThread(), worker)
                    FileResponse(200, body, 1, null)
                }
            }
            task.join()
            assertTrue(task.isCancelled)
            assertTrue(closedOn.isCompleted)
            assertSame(worker, closedOn.await())
        }
    }

    @Test fun refusesMismatchedOffsetsAndTruncatedPayloads() {
        for (bad in listOf(FileResponse(206, "ab".byteInputStream(), 2, "bytes 2-3/4"),
            FileResponse(200, "ab".byteInputStream(), 4, null))) {
            assertThrows(IllegalStateException::class.java) {
                runBlocking { receiveFile(temp.resolve("bad"), 4, 0, 4, true, Transfer(), Dispatchers.IO) { bad } }
            }
        }
        assertTrue(TransferStats(4096, 8192, 2048).summary().contains("2s left"))
        assertNull(TransferStats(4000, null, 120).fraction)
    }
}
