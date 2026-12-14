package com.smushytaco.apkshelf.cli

import com.smushytaco.apkshelf.*
import javafx.application.Platform
import javafx.geometry.Rectangle2D
import javafx.scene.SnapshotParameters
import javafx.scene.image.PixelFormat
import javafx.scene.paint.Color
import javafx.scene.transform.Scale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes

internal fun terminalQr(data: ByteArray): String {
    val image = ImageIO.read(data.inputStream())
    // Explicit background and foreground keep the white quiet zone on a dark terminal.
    fun dark(x: Int, y: Int) = y < image.height && image.getRGB(x, y) and 255 < 128
    return (QR_SCALE / 2 until image.height step QR_SCALE * 2).joinToString("\n") { y ->
        buildString {
            append("\u001b[30;107m")
            for (x in QR_SCALE / 2 until image.width step QR_SCALE) {
                val top = dark(x, y)
                val bottom = dark(x, y + QR_SCALE)
                append(when { top && bottom -> '█'; top -> '▀'; bottom -> '▄'; else -> ' ' })
            }
            append("\u001b[0m")
        }
    }
}

private fun BufferedImage.png() = ByteArrayOutputStream().also { check(ImageIO.write(this, "png", it)) }.toByteArray()

internal fun artworkPng(bytes: ByteArray): ByteArray = MemoryCacheImageInputStream(bytes.inputStream()).use { stream ->
    val reader = ImageIO.getImageReaders(stream).asSequence().firstOrNull() ?: error(tr("app.actionFailed"))
    try {
        reader.input = stream
        require(reader.getWidth(0).toLong() * reader.getHeight(0) in 1..20_000_000L)
        reader.read(0).png()
    } finally { reader.dispose() }
}

private fun renderIcon(library: Library, release: Release, size: Int): ByteArray {
    val render = FutureTask {
        val node = readLauncherIcon(library, release) ?: return@FutureTask null
        val pixels = IntArray(size * size)
        val snapshot = node.snapshot(SnapshotParameters().apply {
            viewport = Rectangle2D(0.0, 0.0, size.toDouble(), size.toDouble())
            transform = Scale(size / ICON_SIDE, size / ICON_SIDE)
            fill = Color.TRANSPARENT
        }, null)
        snapshot.pixelReader.getPixels(0, 0, size, size, PixelFormat.getIntArgbInstance(), pixels, 0, size)
        BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB).apply {
            setRGB(0, 0, size, size, pixels, 0, size)
        }.png()
    }
    if (Platform.isFxApplicationThread()) render.run()
    else try { Platform.runLater(render) } catch (_: IllegalStateException) { Platform.startup(render) }
    return render.get(60, TimeUnit.SECONDS) ?: missing(release.id)
}

internal suspend fun OkHttpClient.fetchArtwork(url: String, io: CoroutineDispatcher): ByteArray = withContext(io) {
    val request = Request.Builder().url(url).build()
    newCall(request).execute().use { response ->
        check(response.isSuccessful)
        val limit = 24 * 1024 * 1024
        val data = response.body.byteStream().readNBytes(limit + 1)
        check(data.size <= limit)
        data
    }
}

internal suspend fun OkHttpClient.saveArtwork(url: String, path: Path, dispatchers: AppDispatchers): Int {
    val png = online {
        val data = fetchArtwork(url, dispatchers.io)
        withContext(dispatchers.default) { artworkPng(data) }
    }
    withContext(dispatchers.io) { path.writeBytes(png, CREATE_NEW) }
    return png.size
}

internal suspend fun Invocation.artwork() {
    val destination = Path.of(words.last())
    if (a.name == "icon") {
        val size = a.number("size", 16..2048) ?: 512
        destination.writeBytes(renderIcon(library, release(words.first()), size), CREATE_NEW)
        output.row(PathResult(destination.toString(), size = size))
        return
    }
    val pkg = words.first()
    if (!pkg.matches(Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*"))) invalid("PACKAGE")
    val store = play()
    (val packageName, val iconArtwork, val screenshots) = online { store.details(pkg) }
    if (packageName != pkg) missing(pkg)
    val files = buildMap {
        if (!a.has("screenshots") || a.has("icon")) put("icon", iconArtwork.url)
        if (!a.has("icon") || a.has("screenshots")) screenshots.forEachIndexed { i, image ->
            put("screenshot-${i + 1}", image.url)
        }
    }.filterValues { it.startsWith("https://") }
    if (files.isEmpty()) missing(pkg)
    val client = OkHttpClient.Builder().followSslRedirects(false).callTimeout(30, TimeUnit.SECONDS).build()
    withContext(dispatchers.io) { destination.createDirectories() }
    batch(files.keys.toList()) { key ->
        val path = destination.resolve("$pkg-$key.png")
        val size = client.saveArtwork(files.getValue(key), path, dispatchers)
        output.row(PathResult(path.toString(), bytes = size))
    }
}
