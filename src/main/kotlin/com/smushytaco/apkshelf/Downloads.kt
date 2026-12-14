@file:Suppress("kotlin:S1192")

package com.smushytaco.apkshelf

import com.aurora.gplayapi.model.App
import com.smushytaco.apkshelf.cli.QueueItem
import com.smushytaco.apkshelf.cli.QueueMailbox
import com.smushytaco.apkshelf.cli.invalid
import com.smushytaco.apkshelf.cli.missing
import javafx.application.Platform
import javafx.scene.control.Button
import javafx.scene.control.ProgressBar
import javafx.scene.control.Tooltip
import javafx.scene.layout.HBox
import javafx.scene.layout.Priority
import javafx.scene.layout.StackPane
import javafx.scene.layout.VBox
import kotlinx.coroutines.*
import kotlin.time.Duration.Companion.milliseconds

internal data class DownloadKey(val pkg: String, val code: Long?, val target: PlayTarget)

internal class Downloads(private val app: ShelfApp, private val scope: CoroutineScope) {
    private val slots = DownloadSlots(app.settings.simultaneous)
    fun setLimit(limit: Int) = slots.resize(limit)
    private val active = mutableMapOf<DownloadKey, Job>()
    private var nextId = 0
    private class Controls(val snapshot: () -> QueueItem, val apply: (String) -> Unit)

    fun listen(name: String) {
        scope.launch {
            try {
                QueueMailbox(name, app.dispatchers.io).use { mailbox ->
                    while (isActive) {
                        val path = mailbox.receive()
                        if (path == null) delay(120.milliseconds)
                        else mailbox.respond(path, ::command)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { app.say("${tr("app.actionFailed")}  ·  queue $name") }
        }
    }

    private fun command(parts: List<String>): List<QueueItem> {
        fun controls() = rows.children.map { it.properties["queue"] as Controls }
        when (val cmd = parts.first()) {
            "status" -> Unit
            "limit" -> setLimit(parts[1].toInt())
            "add" -> {
                if (app.restoring.get()) invalid("add")
                enqueue(listOf(App(packageName = parts[1])), parts.getOrNull(2)?.toLong(), navigate = false)
            }
            "clear" -> clear.fire()
            "quit" -> invalid("quit")
            else -> {
                val selected = controls().filter { parts[1] == "all" || parts[1] == it.snapshot().id.toString() }
                if (selected.isEmpty()) missing(parts[1])
                selected.forEach { it.apply(cmd) }
            }
        }
        return controls().map { it.snapshot() }
    }
    private val rows = VBox(10.0)
    private fun empty() = emptyMessage(Glyph.DOWNLOAD, tr("downloads.noDownloadsYet"), tr("downloads.appsYouDownloadFromGoogle")).apply {
        styleClass.add("empty-transfers")
        children.add(action(tr("downloads.browseGooglePlay"), "quiet") { app.browsePlay() }.apply { disableProperty().bind(app.restoring) })
    }
    private val clear = action(tr("downloads.clearFinished")) {
        rows.children.removeIf { it.userData == true }
        updateClearButton()
    }.apply { isDisable = true }

    private fun updateClearButton() { clear.isDisable = rows.children.none { it.userData == true } }
    private val scroll = scrollPage(rows).apply {
        visibleProperty().bind(javafx.beans.binding.Bindings.isNotEmpty(rows.children))
    }

    fun show() {
        val empty = empty().apply { visibleProperty().bind(scroll.visibleProperty().not()) }
        clear.text = tr("downloads.clearFinished")
        rows.children.forEach { (it.properties["translate"] as Runnable).run() }
        app.page(3, tr("nav.downloads"), tr("downloads.transferHistoryForThisSession"), StackPane(empty, scroll), clear)
    }

    fun enqueue(items: List<App>, code: Long? = null, store: PlayStore = app.play, navigate: Boolean = true) {
        for (item in items) {
            val key = DownloadKey(item.packageName, code, store.target)
            if (key in active) continue
            val name = item.displayName.ifBlank { item.packageName }
            fun title() = code?.let { tr("downloads.code", name, it.toString()) } ?: name
            val status = label(tr("downloads.queued"), "muted").apply { isWrapText = true }
            val progressBar = ProgressBar(0.0).apply { maxWidth = Double.MAX_VALUE }
            val stats = label("", "cell-detail").apply { isWrapText = true }
            val cancel = action(tr("common.cancel")) { active[key]?.cancel() }
            val pause = Button(tr("downloads.pause"))
            val state = StackPane(Glyph.DOWNLOAD.node()).apply { styleClass.add("metric-icon") }
            val entry = card(gap = 10.0)
            var latest: TransferStats? = null
            var activity: () -> String = { tr("downloads.queued") }
            var failed = false
            var cancelled = false
            val queueId = ++nextId
            lateinit var control: Transfer
            control = Transfer(slots, onActive = {
                Platform.runLater {
                    if (entry.userData != true && !control.isPaused) status.text = activity()
                }
            }) { sample ->
                Platform.runLater {
                    if (entry.userData != true) {
                        progressBar.progress = sample.fraction ?: ProgressBar.INDETERMINATE_PROGRESS
                        latest = sample
                        stats.text = if (control.isPaused) sample.copy(rate = 0).summary() else sample.summary()
                    }
                }
            }
            pause.setOnAction {
                if (control.isPaused) {
                    control.resume()
                    pause.text = tr("downloads.pause")
                    status.text = if (control.holding) activity() else tr("downloads.queued")
                } else {
                    control.pause()
                    pause.text = tr("downloads.resume")
                    status.text = tr("downloads.paused")
                    latest?.let { stats.text = it.copy(rate = 0).summary() }
                }
            }
            val heading = label(title(), "group-title").apply { tooltip = Tooltip(text) }
            entry.properties["queue"] = Controls({
                QueueItem(queueId, "${item.packageName}  ·  ${code ?: tr("versions.latestAvailable")}  ·  ${store.target}", when {
                    failed -> "failed"
                    cancelled -> "cancelled"
                    entry.userData == true -> "saved"
                    pause.isDisable -> "importing"
                    control.isPaused -> "paused"
                    control.holding -> "active"
                    else -> "queued"
                })
            }) { cmd ->
                if (entry.userData == true) {
                    if (cmd == "retry" && (failed || cancelled)) enqueue(listOf(item), code, store, navigate = false)
                } else if (!pause.isDisable) when (cmd) {
                    "cancel" -> cancel.fire()
                    "pause" -> if (!control.isPaused) pause.fire()
                    "resume" -> if (control.isPaused) pause.fire()
                }
            }
            entry.properties["translate"] = Runnable {
                heading.text = title()
                heading.tooltip.text = heading.text
                cancel.text = if (failed) tr("downloads.retry") else tr("common.cancel")
                pause.text = if (control.isPaused) tr("downloads.resume") else tr("downloads.pause")
                status.text = when {
                    entry.userData == true -> activity()
                    control.isPaused -> tr("downloads.paused")
                    !control.holding -> tr("downloads.queued")
                    else -> activity()
                }
                if (entry.userData != true && !pause.isDisable) {
                    latest?.let { stats.text = (if (control.isPaused) it.copy(rate = 0) else it).summary() }
                }
            }
            val summary = VBox(3.0, heading,
                label(item.packageName, "muted")).apply { minWidth = 0.0; HBox.setHgrow(this, Priority.ALWAYS) }
            entry.children.addAll(row(state, summary, pause, cancel),
                label(store.target.toString(), "muted").apply { isWrapText = true },
                progressBar, stats, status)
            stats.visibleProperty().bind(stats.textProperty().isNotEmpty)
            stats.managedProperty().bind(stats.visibleProperty())
            rows.children.add(0, entry)
            val transfer = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    control.checkpoint()
                    progressBar.progress = ProgressBar.INDETERMINATE_PROGRESS
                    activity = { tr("downloads.requestingDelivery") }
                    status.text = activity()
                    val result = store.download(app.library, item.packageName, app.dispatchers.io, code, control, beforeImport = {
                        @Suppress("kotlin:S6311")
                        withContext(app.uiDispatcher) {
                            control.checkpoint()
                            pause.isDisable = true
                            cancel.isDisable = true
                            stats.text = ""
                        }
                    }) { message ->
                        Platform.runLater {
                            if (entry.userData != true) {
                                activity = message
                                if (!control.isPaused) status.text = message()
                            }
                        }
                    }
                    activity = { tr("downloads.saved", result.version, bytes(result.size)) }
                    status.text = activity()
                    progressBar.progress = 1.0
                    state.children.setAll(Glyph.CHECK.node())
                    status.styleClass.add("transfer-success")
                    app.releaseAdded(result)
                } catch (_: CancellationException) {
                    cancelled = true
                    activity = { tr("common.cancelled") }
                    status.text = activity()
                    state.styleClass.add("inactive")
                    progressBar.progress = 0.0
                } catch (e: Exception) {
                    failed = true
                    val detail = e.localizedMessage?.take(260) ?: e.javaClass.simpleName
                    activity = { tr("downloads.failed", detail) }
                    status.text = activity()
                    progressBar.progress = 0.0
                    status.styleClass.add("transfer-error")
                    state.children.setAll(Glyph.INFO.node())
                    state.styleClass.add("failed")
                    cancel.text = tr("downloads.retry")
                    cancel.setOnAction { enqueue(listOf(item), code, store) }
                } finally {
                    control.release()
                    stats.text = ""
                    pause.isVisible = false
                    pause.isManaged = false
                    cancel.isDisable = false
                    entry.userData = true
                    updateClearButton()
                    progressBar.isVisible = false
                    progressBar.isManaged = false
                    active.remove(key)
                    if (!failed) {
                        cancel.isVisible = false
                        cancel.isManaged = false
                    }
                    app.transferCount(active.size)
                }
            }
            active[key] = transfer
            transfer.start()
        }
        app.transferCount(active.size)
        if (navigate) show()
    }
}
