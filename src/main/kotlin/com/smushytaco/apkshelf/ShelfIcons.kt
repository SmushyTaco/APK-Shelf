package com.smushytaco.apkshelf

import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.xml.ResXmlElement
import com.reandroid.arsc.value.ValueType
import javafx.beans.property.ReadOnlyObjectWrapper
import javafx.geometry.Rectangle2D
import javafx.scene.Group
import javafx.scene.Node
import javafx.scene.SnapshotParameters
import javafx.scene.control.TableCell
import javafx.scene.control.TableColumn
import javafx.scene.control.Tooltip
import javafx.scene.image.Image
import javafx.scene.image.ImageView
import javafx.scene.image.PixelFormat
import javafx.scene.image.WritableImage
import javafx.scene.layout.StackPane
import javafx.scene.layout.VBox
import javafx.scene.paint.Color
import javafx.scene.shape.Rectangle
import javafx.scene.shape.SVGPath
import javafx.scene.transform.Scale
import kotlinx.coroutines.*
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import kotlin.io.path.fileSize
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile

internal const val ICON_SIDE = 64.0
private const val SIDE = ICON_SIDE

internal class ShelfIcons(private val library: Library, private val scope: CoroutineScope, io: CoroutineDispatcher) {
    private val reader = io.limitedParallelism(1)
    private val cache = object : LinkedHashMap<String, Image?>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Image?>?) = size > 128
    }

    fun badge(release: Release): Node {
        val image = cache[release.id]
        return if (image != null) ImageView(image).apply { fitWidth = 54.0; fitHeight = 54.0 }
        else label(release.title.take(1).uppercase(), "app-initial").apply { styleClass.add("release-initial") }
    }

    fun column() = TableColumn<Release, Release>(tr("common.application")).apply {
        prefWidth = 255.0
        minWidth = 155.0
        setCellValueFactory { ReadOnlyObjectWrapper(it.value) }
        comparator = compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }
        setCellFactory {
            object : TableCell<Release, Release>() {
                private var job: Job? = null
                private val initial = label("", "app-initial")
                private val icon = ImageView().apply { fitWidth = 32.0; fitHeight = 32.0 }
                private val badge = StackPane(initial).apply { minWidth = 28.0 }
                private val name = label("", "app-name")
                private val pkg = label("", "cell-detail")
                private val content = row(badge, VBox(2.0, name, pkg).apply {
                    alignment = javafx.geometry.Pos.CENTER_LEFT
                    minWidth = 0.0
                })
                init { content.prefWidthProperty().bind(widthProperty().subtract(18)) }
                override fun updateItem(value: Release?, empty: Boolean) {
                    super.updateItem(value, empty)
                    job?.cancel()
                    graphic = null
                    tooltip = null
                    if (value == null || empty) return
                    name.text = value.title
                    pkg.text = value.pkg
                    tooltip = Tooltip("${value.title}\n${value.pkg}")
                    initial.text = value.title.take(1).uppercase()
                    badge.children.setAll(initial)
                    graphic = content
                    job = scope.launch {
                        val image = if (cache.containsKey(value.id)) cache[value.id] else {
                            val rendered = try {
                                val node = withContext(reader) { readLauncherIcon(library, value) }
                                node?.snapshot(SnapshotParameters().apply {
                                    fill = Color.TRANSPARENT
                                    viewport = Rectangle2D(0.0, 0.0, SIDE, SIDE)
                                }, null)
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { null }
                            cache[value.id] = rendered
                            rendered
                        }
                        if (item?.id == value.id && image != null) {
                            icon.image = image
                            badge.children.setAll(icon)
                        }
                    }
                }
            }
        }
    }
}

// Resolve resource IDs from the manifest, including resources delivered in density splits.
// Only detached nodes are built off-thread. Rendering and cell updates run on JavaFX.
internal class LauncherIcon(private val paths: List<Path>) {
    private val modules = mutableMapOf<Path, ApkModule>()
    private fun module(path: Path) = modules.getOrPut(path) { ApkModule.loadApkFile(path.toFile()) }

    fun read(): Node? = try {
        val manifest = module(paths.first()).androidManifest
        drawable(manifest.iconResourceId, 0) ?: drawable(manifest.roundIconResourceId, 0)
    } finally {
        modules.values.forEach { it.close() }
    }

    private fun drawable(id: Int, depth: Int): Node? {
        if (depth > 6 || id == 0) return null
        for (path in paths) {
            val apk = module(path)
            val entries = apk.tableBlock?.getResource(id)?.iterator()?.asSequence() ?: continue
            for (entry in entries.sortedByDescending { it.resConfig.densityValue }) {
                val value = entry.resValue ?: continue
                if (value.valueType.isReference) {
                    drawable(value.data, depth + 1)?.let { return it }
                    continue
                }
                if (value.valueType.isColor) return Rectangle(SIDE, SIDE, color(value.data))
                if (value.valueType != ValueType.STRING) continue
                val name = entry.valueAsString ?: continue
                val node = path.readZip { root ->
                    val file = root.resolve(name)
                    if (file.zipName != name || !file.isRegularFile() || file.fileSize() !in 1..4_194_304L) return@readZip null
                    if (name.endsWith(".xml")) {
                        val element = apk.loadResXmlDocument(name).documentElement ?: return@readZip null
                        xml(element, depth + 1)
                    } else file.inputStream().use { raster(it) }
                }
                if (node != null) return node
            }
        }
        return null
    }

    private fun raster(input: java.io.InputStream): ImageView? = MemoryCacheImageInputStream(input).use { stream ->
        val decoder = ImageIO.getImageReaders(stream).asSequence().firstOrNull() ?: return null
        try {
            decoder.input = stream
            val w = decoder.getWidth(0)
            val h = decoder.getHeight(0)
            if (w !in 1..2048 || h !in 1..2048) return null
            val pixels = decoder.read(0).getRGB(0, 0, w, h, null, 0, w)
            val image = WritableImage(w, h)
            image.pixelWriter.setPixels(0, 0, w, h, PixelFormat.getIntArgbInstance(), pixels, 0, w)
            ImageView(image).apply { fitWidth = SIDE; fitHeight = SIDE }
        } finally { decoder.dispose() }
    }

    private fun color(argb: Int) = Color.rgb((argb ushr 16) and 255, (argb ushr 8) and 255,
        argb and 255, (argb ushr 24) / 255.0)

    private fun ResXmlElement.number(name: String, default: Double) =
        searchAttributeByName(name)?.let {
            if (it.valueType == ValueType.FLOAT) Float.fromBits(it.data).toDouble() else it.data.toDouble()
        } ?: default

    private fun xml(root: ResXmlElement, depth: Int): Node? {
        if (depth > 6) return null
        when (root.name) {
            "adaptive-icon" -> {
                fun layer(name: String): Node? {
                    val child = root.getElement(name) ?: return null
                    val attr = child.searchAttributeByName("drawable")
                    return when {
                        attr == null -> child.elements.asSequence().firstOrNull()?.let { xml(it, depth + 1) }
                        attr.valueType.isColor -> Rectangle(SIDE, SIDE, color(attr.data))
                        else -> drawable(attr.data, depth + 1)
                    }
                }
                val front = layer("foreground") ?: return null
                val layers = Group(*listOfNotNull(layer("background"), front).toTypedArray())
                layers.transforms.add(Scale(1.5, 1.5, SIDE / 2, SIDE / 2))
                return Group(layers).apply {
                    clip = Rectangle(SIDE, SIDE).apply { arcWidth = 26.0; arcHeight = 26.0 }
                }
            }
            "vector", "group" -> {
                val nodes = root.elements.asSequence().take(128).mapNotNull { xml(it, depth + 1) }.toList()
                if (nodes.isEmpty()) return null
                val group = Group(*nodes.toTypedArray())
                if (root.name == "vector") {
                    val w = root.number("viewportWidth", SIDE)
                    val h = root.number("viewportHeight", SIDE)
                    if (w <= 0 || h <= 0) return null
                    group.transforms.add(Scale(SIDE / w, SIDE / h))
                } else {
                    group.translateX = root.number("translateX", 0.0)
                    group.translateY = root.number("translateY", 0.0)
                    group.transforms.add(Scale(root.number("scaleX", 1.0), root.number("scaleY", 1.0),
                        root.number("pivotX", 0.0), root.number("pivotY", 0.0)))
                }
                return group
            }
            "path" -> {
                val data = root.searchAttributeByName("pathData")?.valueAsString ?: return null
                val paint = root.searchAttributeByName("fillColor") ?: return null
                val ink = when {
                    paint.valueType.isColor -> color(paint.data)
                    paint.valueType.isReference -> (drawable(paint.data, depth + 1) as? Rectangle)?.fill
                    else -> null
                } ?: return null
                return SVGPath().apply { content = data; fill = ink; opacity = root.number("fillAlpha", 1.0) }
            }
        }
        return null
    }
}
