package com.smushytaco.apkshelf

import com.sun.net.httpserver.HttpServer
import uk.org.okapibarcode.backend.QrCode
import uk.org.okapibarcode.graphics.Color
import uk.org.okapibarcode.output.Java2DRenderer
import java.awt.image.BufferedImage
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
    val g = image.createGraphics()
    try { Java2DRenderer(g, scale.toDouble(), Color.WHITE, Color.BLACK, 0).render(qr) }
    finally { g.dispose() }
    return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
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
