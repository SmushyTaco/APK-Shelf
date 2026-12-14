package com.smushytaco.apkshelf.cli

import com.smushytaco.apkshelf.LastCheck
import com.smushytaco.apkshelf.PlayStore
import com.smushytaco.apkshelf.tr
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import java.io.BufferedReader
import java.nio.file.Path

// One active shelf and session. No command history, password cache or OS command execution.
internal class ShellState(val options: Arguments, private val input: BufferedReader?) {
    private var root: Path? = null
    var store: PlayStore? = null
        set(value) {
            if (field !== value) lastCheck = null
            field = value
        }
    var lastCheck: LastCheck? = null
    var useDefault = false
    fun bind(path: Path) {
        val key = path.toAbsolutePath().normalize()
        if (root != key) {
            store = null
            root = key
        }
    }

    // A remote "quit" may end the queue while a terminal read is still blocked.
    // Hand that same read back to the shell. Never read ahead into password prompts.
    private var pending: CompletableDeferred<String?>? = null

    fun queueLine(): CompletableDeferred<String?> {
        pending?.let { return it }
        val line = CompletableDeferred<String?>()
        pending = line
        Thread.startVirtualThread {
            try { line.complete(readLine("queue> ")) }
            catch (e: Exception) { line.completeExceptionally(e) }
        }
        return line
    }

    fun consumeLine() { pending = null }

    fun read(prompt: String): String? {
        val line = pending ?: return readLine(prompt)
        return try { runBlocking { line.await() } } finally { consumeLine() }
    }

    private fun readLine(prompt: String): String? {
        if (input != null) return input.readLine()
        return terminal()?.readLine("%s", if (options.unattended) "" else prompt)
    }
}

// Quote an entire argument or part of one. A doubled quote inside quotes is literal.
// Backslashes stay literal for Windows paths, including UNC paths and trailing slashes.
internal fun splitCommand(line: String): Array<String> {
    val words = mutableListOf<String>()
    val word = StringBuilder()
    var quote: Char? = null
    var started = false
    var i = 0
    while (i < line.length) {
        val c = line[i++]
        when {
            c == quote -> if (line.getOrNull(i) == c) { word.append(c); i++ } else quote = null
            quote != null -> word.append(c)
            c == '"' || c == '\'' -> { quote = c; started = true }
            c.isWhitespace() -> if (started) {
                words.add(word.toString())
                word.clear()
                started = false
            }
            else -> { word.append(c); started = true }
        }
    }
    if (quote != null) invalid("$quote")
    if (started) words.add(word.toString())
    return words.toTypedArray()
}

internal fun ask(console: java.io.Console, question: String): Boolean {
    val yes = tr("cli.yes")
    val reply = console.readLine("%s  [%s/%s] ", clean(question), yes, tr("cli.no"))?.trim() ?: return false
    return reply.equals(yes, true) || reply.equals("yes", true)
}
