package com.smushytaco.apkshelf

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.future.await
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.nio.file.StandardOpenOption.*
import java.time.Duration
import kotlin.io.path.*
import kotlin.math.ceil

internal class DownloadSlots(limit: Int) {
    private data class State(val limit: Int, val busy: Int = 0)
    private val state = MutableStateFlow(State(limit))
    fun resize(limit: Int) {
        require(limit in 1..8)
        state.update { it.copy(limit = limit) }
    }
    suspend fun acquire() {
        while (true) {
            val free = state.first { (val limit, val busy) -> busy < limit }
            if (state.compareAndSet(free, free.copy(busy = free.busy + 1))) return
        }
    }
    fun release() = state.update { it.copy(busy = it.busy - 1) }
}

internal data class TransferStats(val done: Long, val total: Long?, val rate: Long) {
    val fraction get() = total?.takeIf { it > 0 }?.let { (done.toDouble() / it).coerceIn(0.0, 1.0) }
    fun summary() = buildList {
        fraction?.let { add(tr("downloads.percent", kotlin.math.floor(it * 100) / 100)) }
        val amount = bytes(done)
        add(if (total == null) amount else "$amount / ${bytes(total)}")
        if (rate > 0) {
            add(tr("downloads.speed", bytes(rate)))
            if (total != null && total > done) {
                val s = ceil((total - done).toDouble() / rate).toLong()
                add(when {
                    s >= 3600 -> tr("downloads.hours", s / 3600, s / 60 % 60)
                    s >= 60 -> tr("downloads.minutes", s / 60, s % 60)
                    else -> tr("downloads.seconds", s)
                })
            }
        }
    }.joinToString("  ·  ")
}

internal class Transfer(
    private val slots: DownloadSlots? = null,
    private val onActive: () -> Unit = {},
    private val report: (TransferStats) -> Unit = {}
) {
    private val paused = MutableStateFlow(false)
    @Volatile var holding = false
        private set
    private var started = 0L
    private var baseline = 0L
    private var last = 0L
    val isPaused get() = paused.value
    fun pause() { paused.value = true }
    fun resume() { paused.value = false }

    fun release() {
        if (holding) slots?.release()
        holding = false
    }

    suspend fun checkpoint() {
        currentCoroutineContext().ensureActive()
        while (!holding || isPaused) {
            release()
            paused.first { !it }
            slots?.acquire()
            holding = true
            started = 0
            if (!isPaused) onActive()
        }
    }

    fun progress(done: Long, total: Long?, force: Boolean = false) {
        val now = System.nanoTime()
        if (started == 0L || done < baseline) {
            started = now
            baseline = done
            last = now
            report(TransferStats(done, total, 0))
        } else if (force || now - last >= 250_000_000L) {
            val elapsed = now - started
            val speed = if (elapsed < 100_000_000L) 0 else ((done - baseline) * 1e9 / elapsed).toLong()
            report(TransferStats(done, total, speed))
            last = now
            if (elapsed > 4_000_000_000L) {
                started = now
                baseline = done
            }
        }
    }
}

internal data class FileResponse(val status: Int, val body: InputStream, val length: Long?, val range: String?)

// Only locally formatted delivery diagnostics may pass through to CLI output.
internal sealed interface DeliveryProblem { val reason: String }
internal class InvalidDelivery(override val reason: String) : IllegalArgumentException(reason), DeliveryProblem
internal class TransferFailure(override val reason: String) : IllegalStateException(reason), DeliveryProblem
internal inline fun requireDelivery(valid: Boolean, reason: () -> String) {
    if (!valid) throw InvalidDelivery(reason())
}
private inline fun checkTransfer(valid: Boolean, reason: () -> String) {
    if (!valid) throw TransferFailure(reason())
}

private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build()

internal suspend fun requestFile(origin: URI, cookies: String, offset: Long, io: CoroutineDispatcher): FileResponse {
    var uri = origin
    repeat(6) {
        requireDelivery(uri.scheme.equals("https", true)) { tr("transfers.insecureDeliveryRedirect") }
        val request = HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(30))
        if (cookies.isNotBlank() && uri.authority.equals(origin.authority, true)) request.header("Cookie", cookies)
        if (offset > 0) request.header("Range", "bytes=$offset-")
        val response = client.sendAsync(request.GET().build(), HttpResponse.BodyHandlers.ofInputStream()).await()
        val status = response.statusCode()
        if (status == 200 || status == 206) {
            return FileResponse(status, response.body(), response.headers().firstValueAsLong("Content-Length")
                .orElse(-1).takeIf { it >= 0 }, response.headers().firstValue("Content-Range").orElse(null))
        }
        // Once we have a response, cancellation must not skip closing a rejected body.
        withContext(NonCancellable) {
            withContext(io) { response.body().close() }
        }
        checkTransfer(status in listOf(301, 302, 303, 307, 308)) { tr("transfers.downloadFailedHttp", status.toString()) }
        uri = uri.resolve(response.headers().firstValue("Location").orElseThrow { TransferFailure(tr("transfers.missingDeliveryRedirect")) })
    }
    throw TransferFailure(tr("transfers.tooManyDeliveryRedirects"))
}

// Close the response stream before waiting for resume. Staged bytes stay private to the download.
internal suspend fun receiveFile(
    path: Path, expected: Long, completed: Long, total: Long?, lastFile: Boolean,
    control: Transfer, io: CoroutineDispatcher, open: suspend (Long) -> FileResponse
): Long = withContext(io) {
    var written = 0L
    var size = expected.takeIf { it > 0 }
    do {
        control.checkpoint()
        (val status, val body, val length, val range1 = range) = open(written)
        body.use { input ->
            when (status) {
                200 -> {
                    // A server ignoring Range returned the entire file. Never append this response.
                    written = 0
                    if (size == null) size = length
                }
                206 -> {
                    val range = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(range1.orEmpty())
                        ?: throw TransferFailure(tr("transfers.invalidDownloadRangeFor", path.name))
                    val [start, end, full] = range.groupValues.drop(1).map(String::toLong)
                    checkTransfer(start == written && start <= end && end == full - 1 && (size == null || full == size)) {
                        tr("transfers.mismatchedDownloadRangeFor", path.name)
                    }
                    size = full
                }
                else -> throw TransferFailure(tr("transfers.downloadFailedHttp", status.toString()))
            }
            val knownTotal = total ?: if (lastFile) size?.plus(completed) else null
            control.progress(completed + written, knownTotal, true)
            val mode = if (written == 0L) TRUNCATE_EXISTING else APPEND
            path.outputStream(CREATE, WRITE, mode).buffered().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (!control.isPaused) {
                    currentCoroutineContext().ensureActive()
                    val count = runInterruptible { input.read(buffer) }
                    if (count == -1) {
                        checkTransfer(size == null || written == size) { tr("store.incompleteDownload", path.name) }
                        control.progress(completed + written, knownTotal, true)
                        return@withContext written
                    }
                    output.write(buffer, 0, count)
                    written += count
                    checkTransfer(written <= (size ?: Long.MAX_VALUE)) { tr("transfers.unexpectedFileSize", path.name) }
                    control.progress(completed + written, knownTotal)
                }
            }
        }
    } while (written != size)
    written
}
