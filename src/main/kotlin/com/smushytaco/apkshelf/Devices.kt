package com.smushytaco.apkshelf

import com.smushytaco.apkshelf.platform.PlatformDirectories

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.*

class Devices(overridePath: Path? = Settings.load().adb) {
    private val adb: String = overridePath?.toString() ?: PlatformDirectories().adb()

    private fun run(args: List<String>, output: Path? = null): String {
        val log = Files.createTempFile("apk-shelf-adb-", ".log")
        try {
            val builder = ProcessBuilder(listOf(adb) + args)
            if (output == null) builder.redirectErrorStream(true).redirectOutput(log.toFile())
            else builder.redirectOutput(output.toFile()).redirectError(log.toFile())
            val process = try { builder.start() } catch (e: java.io.IOException) {
                throw IllegalStateException(tr("devices.installAndroidSdkPlatformTools"), e)
            }
            try {
                check(process.waitFor(5, TimeUnit.MINUTES)) { tr("devices.theDeviceTimedOut") }
                val message = log.readText().trim()
                check(process.exitValue() == 0) { message.ifBlank { tr("devices.adbCommandFailed") } }
                return message
            } finally { if (process.isAlive) process.destroyForcibly() }
        } finally { log.deleteIfExists() }
    }
    fun connected(): List<String> = run(listOf("devices")).lineSequence().map { it.split('\t') }
        .filter { it.size == 2 && it[1] == "device" }.map { it[0] }.toList()

    fun install(library: Library, release: Release, serial: String) {
        val files = library.files(release)
        val apks = files.filter { it.extension == "apk" }
        val prefix = listOf("-s", serial)
        run(buildList {
            addAll(prefix)
            addAll(listOf(if (apks.size == 1) "install" else "install-multiple", "-r"))
            apks.mapTo(this) { it.toString() }
        })
        val obbs = files.filter { it.extension == "obb" }
        if (obbs.isNotEmpty()) {
            val dest = "/sdcard/Android/obb/${release.pkg}"
            run(prefix + listOf("shell", "mkdir", "-p", dest))
            obbs.forEach { run(prefix + listOf("push", it.toString(), "$dest/${it.name}")) }
        }
    }

    fun openUrl(serial: String, link: String) {
        val uri = java.net.URI.create(link)
        require(uri.scheme?.lowercase() in setOf("https", "http") && !uri.host.isNullOrBlank()) { tr("devices.enterAnHttpOrHttps") }
        val quotedUrl = "'${uri.toASCIIString().replace("'", "%27")}'"
        run(listOf("-s", serial, "shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", quotedUrl))
    }

    fun screenshot(serial: String, target: Path) {
        val temp = Files.createTempFile(target.toAbsolutePath().parent, ".screenshot-", ".png")
        try {
            run(listOf("-s", serial, "exec-out", "screencap", "-p"), temp)
            require(temp.fileSize() > 8) { tr("devices.deviceReturnedAnEmptyScreenshot") }
            Files.move(temp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.deleteIfExists() }
    }
}
