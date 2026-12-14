package com.smushytaco.apkshelf

import javafx.application.Platform
import javafx.geometry.Rectangle2D
import javafx.scene.Group
import javafx.scene.SnapshotParameters
import javafx.scene.image.PixelBuffer
import javafx.scene.image.PixelFormat
import javafx.scene.image.WritableImage
import javafx.scene.paint.Color
import javafx.scene.shape.SVGPath
import javafx.scene.transform.Scale
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.FutureTask
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory

// Our bundled artwork uses only solid paths and a zero-origin viewBox.
internal fun picture(name: String, width: Double): Group {
    val xml = DocumentBuilderFactory.newInstance().apply {
        @Suppress("HttpUrlsUsage")
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }.newDocumentBuilder()
    val root = requireNotNull(ShelfApp::class.java.getResourceAsStream("$assets$name.svg")).use {
        xml.parse(it).documentElement
    }
    val dimensions = root.getAttribute("viewBox").split(" ").map(String::toDouble)
    val paths = root.getElementsByTagName("path")
    val drawing = Group(javafx.scene.shape.Rectangle(dimensions[2], dimensions[3], Color.TRANSPARENT))
    for (i in 0 until paths.length) {
        val path = paths.item(i) as org.w3c.dom.Element
        drawing.children.add(SVGPath().apply {
            content = path.getAttribute("d")
            fill = Color.web(path.getAttribute("fill"))
        })
    }
    val factor = width / dimensions[2]
    drawing.transforms.add(Scale(factor, factor))
    return Group(drawing).apply { nodeOrientation = javafx.geometry.NodeOrientation.LEFT_TO_RIGHT }
}

internal val iconSizes = listOf(16, 20, 24, 32, 40, 48, 64, 128, 256)

private fun renderMark(size: Int) = picture("mark", size.toDouble()).snapshot(SnapshotParameters().apply {
    fill = Color.TRANSPARENT
    viewport = Rectangle2D(0.0, 0.0, size.toDouble(), size.toDouble())
}, WritableImage(size, size))

internal fun windowMark(size: Int): WritableImage {
    // JavaFX's Windows icon picker skips the INT_ARGB_PRE images returned by snapshot().
    val format = PixelFormat.getByteBgraPreInstance()
    val pixels = ByteBuffer.allocate(size * size * 4)
    renderMark(size).pixelReader.getPixels(0, 0, size, size, format, pixels, size * 4)
    pixels.rewind()
    return WritableImage(PixelBuffer(size, size, pixels, format))
}

// Render every size directly from the bundled vector, including Retina artwork.
internal object DesktopIconRenderer {
    @JvmStatic fun main(args: Array<String>) {
        val linux = args.size == 2 && args.first() == "--linux"
        val output = Path.of(if (linux) args.last() else args.single())
        val chunks = linkedMapOf("icp4" to 16, "icp5" to 32, "icp6" to 64,
            "ic07" to 128, "ic08" to 256, "ic09" to 512, "ic10" to 1024)
        val format = if (linux) "linux" else output.fileName.toString().substringAfterLast('.')
        val sizes = when (format) {
            "linux" -> listOf(32, 48, 64, 128, 256, 512, 1024)
            "ico" -> iconSizes
            "icns" -> chunks.values.toList()
            "png" -> listOf(512)
            else -> error("Unsupported icon format")
        }
        val render = FutureTask {
            sizes.map { size ->
                val pixels = IntArray(size * size)
                renderMark(size).pixelReader.getPixels(0, 0, size, size, PixelFormat.getIntArgbInstance(), pixels, 0, size)
                val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
                image.setRGB(0, 0, size, size, pixels, 0, size)
                ByteArrayOutputStream().apply { check(ImageIO.write(image, "png", this)) }.toByteArray()
            }
        }
        Platform.startup(render)
        val images = try { render.get() } finally { Platform.exit() }
        if (linux) {
            Files.createDirectories(output)
            sizes.zip(images).forEach { [size, png] ->
                // hicolor names the HiDPI slot by logical size and pixel density.
                val slot = if (size == 1024) "512x512@2" else "${size}x$size"
                Files.write(output.resolve("$slot.png"), png)
            }
            return
        }
        Files.createDirectories(output.toAbsolutePath().parent)
        if (format == "png") {
            Files.write(output, images.single())
            return
        }
        if (format == "icns") {
            val buffer = ByteBuffer.allocate(8 + images.sumOf { it.size + 8 })
            buffer.put("icns".encodeToByteArray()).putInt(buffer.capacity())
            chunks.keys.zip(images).forEach { [tag, png] ->
                buffer.put(tag.encodeToByteArray()).putInt(8 + png.size).put(png)
            }
            Files.write(output, buffer.array())
            return
        }
        var offset = 6 + sizes.size * 16
        val ico = ByteBuffer.allocate(offset + images.sumOf { it.size }).order(ByteOrder.LITTLE_ENDIAN)
        ico.putShort(0).putShort(1).putShort(sizes.size.toShort())
        images.forEachIndexed { i, png ->
            val edge = sizes[i].toByte()
            ico.put(edge).put(edge).putShort(0).putShort(1).putShort(32).putInt(png.size).putInt(offset)
            offset += png.size
        }
        images.forEach { ico.put(it) }
        Files.write(output, ico.array())
    }
}
