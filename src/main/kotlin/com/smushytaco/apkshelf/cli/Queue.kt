@file:Suppress("kotlin:S1192")

package com.smushytaco.apkshelf.cli

import com.aurora.gplayapi.PlayException
import com.smushytaco.apkshelf.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds

internal fun queueHelp() = "  add PACKAGE [CODE]    ${tr("common.download")}\n" + listOf("pause" to "downloads.pause", "resume" to "downloads.resume",
    "retry" to "downloads.retry", "cancel" to "common.cancel").joinToString("\n") { [cmd, label] ->
    "  $cmd N|all    ${tr(label)}"
} + "\n  limit N   ${tr("settings.simultaneousDownloads")}\n  status    ${tr("nav.downloads")}\n  clear     ${tr("downloads.clearFinished")}\n  quit      ${tr("common.close")}"

internal data class Download(val pkg: String, val code: Long?, val store: PlayStore)

internal suspend fun Invocation.downloads(requests: List<Download>, store: PlayStore) {
    val limit = a.number("jobs", 1..8) ?: settings.simultaneous
    val retries = a.number("retries", 0..10) ?: 0
    if (requests.isEmpty() && !a.has("listen") && !a.has("interactive")) return
    val queueShell = shell?.takeIf { a.has("interactive") }
    val commands = if (a.has("interactive") && shell == null) Channel<String>(Channel.UNLIMITED) else null
    val archive = library
    if (a.has("interactive")) output.progress(queueHelp())
    fun startInput(commands: Channel<String>) {
        thread(isDaemon = true, name = "apk-shelf-queue-input") {
            try {
                val reader = System.`in`.bufferedReader()
                while (true) {
                    val line = reader.readLine() ?: break
                    if (commands.trySend(line).isFailure || line.trim() == "quit") break
                }
            } finally { commands.close() }
        }
    }
    val pending = requests.distinctBy { (val pkg, val code, val store1 = store) -> DownloadKey(pkg, code, store1.target) }.toMutableList()
    fun Download.label() = "$pkg  ·  ${code ?: tr("versions.latestAvailable")}  ·  ${this.store.target}"
    a["listen"]?.let { QueueMailbox(it, dispatchers.io) }.use { mailbox ->
        if (commands != null) startInput(commands)
        runQueue(pending.map { it.label() }, limit, retries, commands, output, mailbox, queueShell = queueShell, add = { pkg, code, active ->
            val item = Download(pkg, code, store)
            if (active.any { pending[it] == item }) invalid(pkg)
            pending.add(item)
            item.label()
        }) { index, transfer, commit ->
            (val pkg, val code, val store1 = store) = pending[index]
            store1.download(archive, pkg, dispatchers.io, code, transfer, commit) {
                output.progress("${index + 1}  ${it()}")
            }.fields()
        }
    }
}

// Only show messages from our own delivery checks. Service errors can include signed URLs.
internal fun downloadReason(error: Exception, importing: Boolean): String = when (error) {
    is DeliveryProblem -> error.reason
    is PlayException.Unauthorized -> tr("store.googlePlayRejectedTheSign")
    is PlayException.AppNotPurchased -> tr("cli.purchase")
    is PlayException.AppNotSupported -> tr("cli.unsupported")
    is PlayException.AppRemoved, is PlayException.NotFound -> tr("common.noMatches")
    is PlayException.NoFilesAvailable -> tr("store.playDidNotSupplyA")
    is java.net.SocketTimeoutException, is java.net.http.HttpTimeoutException -> tr("cli.timeout")
    is java.nio.file.FileSystemException, is java.sql.SQLException -> tr("app.apkShelfCouldntOpen", tr("settings.libraryFolder"))
    is java.io.IOException -> if (importing) tr("app.libraryUnavailable") else tr("cli.network")
    else -> if (importing) tr("shelf.importAndroidPackages") else tr("downloads.requestingDelivery")
}

private class Task(val index: Int, val label: String) {
    lateinit var job: Job
    lateinit var control: Transfer
    var importing = false
    var visible = true
    var result: ResultRow? = null
    var error: Failure? = null
    val prefix = "${index + 1}  $label"
}

// Queue mutations and commands run on the invoking runBlocking event loop.
// Only network/file transfer and its progress callbacks run on worker threads.
internal suspend fun runQueue(
    labels: List<String>, limit: Int, retries: Int, input: Channel<String>?, output: Output,
    mailbox: QueueMailbox? = null,
    add: ((String, Long?, List<Int>) -> String)? = null,
    queueShell: ShellState? = null,
    fetch: suspend (Int, Transfer, suspend () -> Unit) -> ResultRow
) = supervisorScope {
    val slots = DownloadSlots(limit)
    val tasks = labels.mapIndexed(::Task).toMutableList()
    val queueContext = coroutineContext.minusKey(Job)
    fun start(task: Task) {
        task.visible = true
        task.importing = false
        task.error = null
        task.control = Transfer(slots, { output.progress("${task.prefix}  ${tr("downloads.requestingDelivery")}") }) {
            output.progress("${task.index + 1}  ${it.summary()}")
        }
        task.job = launch(start = CoroutineStart.UNDISPATCHED) {
            for (attempt in 0..retries) {
                try {
                    task.control.checkpoint()
                    task.result = fetch(task.index, task.control) {
                        withContext(queueContext) {
                            task.control.checkpoint()
                            task.importing = true
                        }
                    }
                    output.progress("${task.prefix}  ${tr("common.ok")}")
                    return@launch
                } catch (_: CancellationException) {
                    task.error = Failure(130, tr("common.cancelled"))
                    return@launch
                } catch (e: Exception) {
                    if (attempt == retries || task.importing) {
                        task.error = Failure(if (task.importing) 6 else 5, tr("downloads.failed", downloadReason(e, task.importing)))
                        output.progress("${task.index + 1}  ${task.error?.message}")
                        return@launch
                    }
                    output.progress("${task.prefix}  ${tr("downloads.retry")}")
                } finally { task.control.release() }
                try { delay((500L shl attempt.coerceAtMost(4)).milliseconds) }
                catch (_: CancellationException) {
                    task.error = Failure(130, tr("common.cancelled"))
                    return@launch
                }
            }
        }
    }
    tasks.forEach(::start)
    if (input != null || mailbox != null || queueShell != null) {
        var quitting = false
        suspend fun handle(parts: List<String>): List<QueueItem> {
            val cmd = parts.first()
            val target = parts.getOrNull(1)
            val selected = tasks.filter { it.visible && (target == "all" || target == (it.index + 1).toString()) }
            when (cmd) {
                "add" -> {
                    val label = add?.invoke(parts[1], parts.getOrNull(2)?.toLong(),
                        tasks.filter { it.job.isActive }.map { it.index }) ?: invalid("add")
                    Task(tasks.size, label).also { tasks.add(it); start(it) }
                }
                "quit" -> quitting = true
                "status" -> Unit
                "limit" -> slots.resize(parts[1].toInt())
                "clear" -> tasks.filter { it.job.isCompleted }.forEach { it.visible = false }
                else -> {
                    if (selected.isEmpty()) missing(parts[1])
                    for (task in selected) {
                        if (cmd == "retry" && task.job.isCompleted && task.result == null) start(task)
                        else if (!task.importing && task.job.isActive) when (cmd) {
                            "pause" -> task.control.pause()
                            "resume" -> task.control.resume()
                            "cancel" -> task.job.cancelAndJoin()
                        }
                    }
                }
            }
            return tasks.filter { it.visible }.map {
                QueueItem(it.index + 1, it.label, when {
                    it.result != null -> "saved"
                    it.error?.status == 130 -> "cancelled"
                    it.error != null -> "failed"
                    it.control.isPaused -> "paused"
                    it.importing -> "importing"
                    it.control.holding -> "active"
                    else -> "queued"
                })
            }
        }
        while (!quitting) {
            val path = mailbox?.receive()
            if (path != null) {
                mailbox.respond(path, ::handle)
            } else if (input == null && queueShell == null) delay(120.milliseconds)
            else {
                val line = if (queueShell != null) {
                    val pending = queueShell.queueLine()
                    if (mailbox != null && withTimeoutOrNull(120.milliseconds) { pending.join() } == null) continue
                    try { pending.await() } finally { queueShell.consumeLine() }
                } else {
                    requireNotNull(input)
                    val next = if (mailbox == null) input.receiveCatching()
                        else withTimeoutOrNull(120.milliseconds) { input.receiveCatching() } ?: continue
                    next.getOrNull()
                } ?: break
                try {
                    handle(queueParts(line)).forEach { (val id, val label, val state) ->
                        output.progress("$id  $label  ${queueState(
                            state
                        )}") }
                } catch (_: Failure) { output.progress(queueHelp()) }
            }
        }
        tasks.forEach { it.control.resume() }
    }
    tasks.map { it.job }.joinAll()
    for (task in tasks) {
        val result = task.result
        if (result != null) output.row(result)
        else output.failure(task.error ?: Failure(130, tr("common.cancelled")), task.label)
    }
}
