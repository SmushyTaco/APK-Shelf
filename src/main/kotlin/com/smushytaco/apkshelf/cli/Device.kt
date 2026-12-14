package com.smushytaco.apkshelf.cli

import com.smushytaco.apkshelf.Devices
import com.smushytaco.apkshelf.Share
import com.smushytaco.apkshelf.qrPng
import com.smushytaco.apkshelf.tr
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import java.net.Inet4Address
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import kotlin.io.path.writeBytes
import kotlin.time.Duration.Companion.milliseconds

private inline fun <T> adb(action: () -> T) = try {
    action()
} catch (_: IllegalArgumentException) {
    throw Failure(2, tr("devices.enterAnHttpOrHttps"))
} catch (e: Exception) {
    throw Failure(7, e.message ?: tr("devices.adbCommandFailed"))
}

internal suspend fun Invocation.device() {
    val devices by lazy { Devices(settings.adb) }
    when (a.name) {
        "devices" -> adb { devices.connected() }.forEach { output.row(SerialResult(it)) }
        "open" -> {
            adb { devices.openUrl(words.first(), words.last()) }
            output.row(SerialResult(words.first()))
        }
        "install" -> {
            val releases = words.dropLast(1).distinct().map { release(it) }
            if (releases.distinctBy { it.pkg }.size != releases.size) throw Failure(2, tr("shelf.chooseOneReleasePerApp"))
            batch(releases) {
                adb { devices.install(library, it, words.last()) }
                output.row(InstallResult(it.id, words.last()))
            }
        }
        "screenshot", "qr" -> {
            val path = words.getOrNull(1)?.let { Path.of(it) }
            if (a.name == "qr") {
                if (a.json && path == null) invalid("PNG")
                val png = qrPng(words.first())
                path?.writeBytes(png, CREATE_NEW)
                if (a.has("terminal") || path == null) output.text(terminalQr(png))
            } else adb { devices.screenshot(words.first(), requireNotNull(path)) }
            if (path != null) output.row(PathResult(path.toString()))
        }
        "addresses" -> Share.addresses().forEach { output.row(AddressResult(it.hostAddress)) }
        "share" -> {
            val seconds = if (a.has("forever")) null else a.number("seconds") ?: 300
            val address = when (val ip = a["bind"] ?: "127.0.0.1") {
                "127.0.0.1" -> Inet4Address.ofLiteral(ip)
                else -> Share.addresses().find { it.hostAddress == ip } ?: invalid("--bind  ·  apk-shelf addresses")
            }
            Share.start(library, release(words.single()), address).use { share ->
                if (a.has("qr") || a.has("terminal")) {
                    val png = qrPng(share.url)
                    a["qr"]?.let { Path.of(it).writeBytes(png, CREATE_NEW) }
                    if (a.has("terminal")) output.text(terminalQr(png))
                }
                output.row(ShareResult(share.url, seconds, a["qr"]))
                // Publish the link while the server is still accepting requests.
                output.finish("share")
                if (seconds == null) awaitCancellation() else delay((seconds * 1000L).milliseconds)
            }
        }
    }
}
