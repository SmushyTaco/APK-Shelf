package com.smushytaco.apkshelf.cli

import com.smushytaco.apkshelf.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption.*
import java.nio.file.attribute.PosixFilePermissions
import java.util.*
import kotlin.io.path.*
import kotlin.time.Duration.Companion.milliseconds

// Control files live in the OS user's private data directory, independent of shared libraries.
// A new random directory on each start prevents stale commands from reaching a later queue.
@Serializable
internal data class QueueItem(val id: Int, val label: String, val state: String) : ResultRow

@Serializable
private data class QueueRequest(val command: String)

@Serializable
internal data class QueueReply(val items: List<QueueItem> = emptyList(), val error: String? = null)

internal fun queueDirectory(): Path = Path.of(System.getProperty("user.home"), ".apk-shelf", "queues")

internal fun checkQueueName(name: String): String =
    name.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,48}")) } ?: invalid("--listen NAME")

internal fun queueParts(line: String): List<String> {
    val parts = line.trim().split(Regex("\\s+"))
    val arg = parts.getOrNull(1)
    val valid = when (parts.first()) {
        "status", "clear", "quit" -> parts.size == 1
        "limit" -> parts.size == 2 && arg?.toIntOrNull() in 1..8
        "pause", "resume", "retry", "cancel" -> parts.size == 2 && (arg == "all" || (arg?.toIntOrNull() ?: 0) > 0)
        "add" -> parts.size in 2..3 && arg != null && arg.length <= 255 &&
            arg.matches(Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*")) &&
            (parts.size == 2 || parts[2].toLongOrNull() in 1L..2_100_000_000L)
        else -> false
    }
    if (!valid) invalid("queue")
    return parts
}

internal class QueueMailbox(name: String, private val io: CoroutineDispatcher, root: Path = queueDirectory()) : AutoCloseable {
    private val key = checkQueueName(name)
    private val directory = root.resolve("queue-$key")
    private val channel: FileChannel
    private val inbox: Path
    private val current = directory.resolve("active")

    init {
        root.createDirectories()
        require(!root.isSymbolicLink())
        if ("posix" in root.fileSystem.supportedFileAttributeViews()) {
            Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx------"))
        }
        directory.createDirectories()
        require(!directory.isSymbolicLink())
        channel = FileChannel.open(directory.resolve("lock"), WRITE, CREATE, LinkOption.NOFOLLOW_LINKS)
        try {
            if (channel.tryLock() == null) invalid("--listen $key")
            inbox = directory.resolve(UUID.randomUUID().toString()).createDirectory()
            current.deleteIfExists()
            current.writeText(inbox.name, options = arrayOf(CREATE_NEW))
        } catch (e: Exception) { channel.close(); throw e }
    }

    suspend fun receive(): Path? = withContext(io) {
        inbox.listDirectoryEntries("*.request").firstOrNull { it.isRegularFile(LinkOption.NOFOLLOW_LINKS) }
    }

    suspend fun respond(path: Path, handle: suspend (List<String>) -> List<QueueItem>) {
        val reply = try {
            val request = withContext(io) { path.inputStream(LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(1025) } }
            if (request.size > 1024) invalid("queue")
            QueueReply(handle(queueParts(Json.decodeFromString<QueueRequest>(request.decodeToString()).command)))
        } catch (e: CancellationException) { throw e }
        catch (e: Failure) { QueueReply(error = e.message) }
        catch (_: Exception) { QueueReply(error = tr("app.actionFailed")) }
        withContext(io) {
            val destination = path.resolveSibling(path.nameWithoutExtension + ".reply")
            val tmp = Files.createTempFile(directory, "reply", ".tmp")
            try {
                tmp.writeText(Json.encodeToString(reply))
                // The client owns removal of the response after the last command (including quit).
                Files.move(tmp, directory.resolve(destination.name), StandardCopyOption.ATOMIC_MOVE)
            } finally { tmp.deleteIfExists(); path.deleteIfExists() }
        }
    }

    override fun close() {
        channel.use {
            current.deleteIfExists()
            inbox.listDirectoryEntries().forEach { it.deleteIfExists() }
            inbox.deleteIfExists()
        }
    }
}

internal suspend fun sendQueue(root: Path, name: String, line: String, io: CoroutineDispatcher): QueueReply = withContext(io) {
    queueParts(line)
    val directory = root.resolve("queue-${checkQueueName(name)}")
    val current = directory.resolve("active")
    if (!current.isRegularFile(LinkOption.NOFOLLOW_LINKS)) missing(name)
    val inbox = directory.resolve(UUID.fromString(current.readText()).toString())
    val id = UUID.randomUUID().toString()
    val request = inbox.resolve("$id.request")
    val reply = directory.resolve("$id.reply")
    val tmp = directory.resolve("$id.tmp")
    try {
        tmp.writeText(Json.encodeToString(QueueRequest(line)), options = arrayOf(CREATE_NEW))
        Files.move(tmp, request, StandardCopyOption.ATOMIC_MOVE)
        repeat(200) {
            if (reply.isRegularFile(LinkOption.NOFOLLOW_LINKS)) {
                return@withContext Json.decodeFromString<QueueReply>(reply.readText())
            }
            delay(50.milliseconds)
        }
        missing(name)
    } finally {
        tmp.deleteIfExists()
        request.deleteIfExists()
        reply.deleteIfExists()
    }
}

internal suspend fun Invocation.queueClient() {
    val line = words.drop(1).joinToString(" ").ifEmpty { "status" }
    (val items, val error) = sendQueue(queueDirectory(), words.first(), line, dispatchers.io)
    error?.let { throw Failure(2, it) }
    items.forEach(output::row)
}
