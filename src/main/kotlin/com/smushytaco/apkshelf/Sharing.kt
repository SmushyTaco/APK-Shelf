package com.smushytaco.apkshelf

import com.sun.net.httpserver.HttpServer
import uk.org.okapibarcode.backend.QrCode
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.nio.file.Files
import java.util.*
import javax.imageio.ImageIO
import kotlin.io.path.fileSize

internal const val QR_SCALE = 6

fun qrPng(text: String): ByteArray {
    val qr = QrCode().apply {
        quietZoneHorizontal = 4
        quietZoneVertical = 4
        content = text
    }
    val scale = QR_SCALE
    val image = BufferedImage(qr.width * scale, qr.height * scale, BufferedImage.TYPE_INT_RGB)
    // QR modules are whole pixels. Paint the raster directly so AWT never needs to
    // start AppKit after the JavaFX event loop has stopped on macOS.
    val pixels = (image.raster.dataBuffer as DataBufferInt).data
    pixels.fill(0xffffff)
    for (rect in qr.rectangles) {
        val left = (qr.quietZoneHorizontal + rect.x.toInt()) * scale
        val top = (qr.quietZoneVertical + rect.y.toInt()) * scale
        val width = rect.width.toInt() * scale
        for (y in top until top + rect.height.toInt() * scale) {
            val start = y * image.width + left
            pixels.fill(0, start, start + width)
        }
    }
    return ByteArrayOutputStream().also { check(ImageIO.write(image, "png", it)) }.toByteArray()
}

class Share private constructor(private val server: HttpServer, val url: String) : AutoCloseable {
    override fun close() = server.stop(0)
    companion object {
        fun addresses(): List<Inet4Address> = NetworkInterface.networkInterfaces().use { interfaces ->
            interfaces.filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses() }
                .filter { it is Inet4Address && !it.isLinkLocalAddress }.map { it as Inet4Address }.toList()
        }
        fun start(library: Library, release: Release, address: Inet4Address): Share {
            val files = library.files(release)
            val single = files.size == 1
            val filename = "${release.pkg}-${release.code}." + if (single) "apk" else "zip"
            val path = "/${UUID.randomUUID()}/$filename"
            val server = HttpServer.create(InetSocketAddress(address, 0), 0)
            server.createContext(path) { exchange ->
                exchange.use { ex ->
                    when {
                        ex.requestURI.rawPath != path -> ex.sendResponseHeaders(404, -1)
                        ex.requestMethod != "GET" -> ex.sendResponseHeaders(405, -1)
                        else -> {
                            ex.responseHeaders["Content-Type"] = if (single) "application/vnd.android.package-archive" else "application/zip"
                            ex.responseHeaders["Content-Disposition"] = "attachment; filename=\"$filename\""
                            ex.sendResponseHeaders(200, if (single) files.single().fileSize() else 0)
                            if (single) Files.copy(files.single(), ex.responseBody)
                            else writeReleaseZip(ex.responseBody, files)
                        }
                    }
                }
            }
            server.start()
            @Suppress("HttpUrlsUsage")
            return Share(server, "http://${address.hostAddress}:${server.address.port}$path")
        }
    }
}
