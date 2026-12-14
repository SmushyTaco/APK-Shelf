@file:Suppress("kotlin:S1192")

package com.smushytaco.apkshelf.cli

import com.smushytaco.apkshelf.platform.DesktopPlatform
import com.smushytaco.apkshelf.tr
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.*
import java.util.*
import java.util.concurrent.TimeUnit
import kotlin.io.path.*

internal fun Invocation.integrate() {
    val remove = a.name == "uninstall-cli"
    val platform = DesktopPlatform.current
    val user = Path.of(System.getProperty("user.home"))
    if (env("FLATPAK_ID") != null || Path.of("/.flatpak-info").isRegularFile()) invalid("flatpak-cli.sh ${a.name}")
    val application = System.getProperty("jpackage.app-path") ?: invalid("jpackage.app-path")
    val launcher = when (platform) {
        DesktopPlatform.WINDOWS -> Path.of(application).resolveSibling("apk-shelf.exe")
        DesktopPlatform.MAC -> Path.of(application).resolveSibling("apk-shelf")
        DesktopPlatform.LINUX -> env("APPIMAGE")?.let { Path.of(it) } ?: Path.of(application)
    }.toRealPath()
    if (platform == DesktopPlatform.WINDOWS) {
        if (a.has("bin") || a.has("shell")) invalid("Windows")
        val state = windowsIntegration(launcher.parent, remove)
        if (state == "added" || state == "removed") com.smushytaco.apkshelf.broadcastEnvironmentChange()
        output.row(PathStatus(launcher.parent.toString(), state))
        return
    }
    val bin = a["bin"]?.let { Path.of(it).toAbsolutePath().normalize() } ?: user.resolve(".local/bin")
    val shell = a["shell"]
    if (shell != null && (a.has("bin") || shell !in listOf("bash", "zsh", "fish"))) invalid("--shell")
    val managed = listOf("/usr/bin/apk-shelf", "/usr/local/bin/apk-shelf").map { Path.of(it) }
        .firstOrNull { it.exists() && Files.isSameFile(it, launcher) }
    if (managed != null && ((!a.has("bin") && !remove) || (bin.isDirectory() && Files.isSameFile(bin, managed.parent)))) {
        output.row(PathStatus(managed.toString(), "system"))
        return
    }
    val link = bin.resolve("apk-shelf")
    val changed = userLink(launcher, link, remove)
    try {
        if (shell != null) shellPath(user, shell, remove)
    } catch (e: Exception) {
        if (changed && !remove) userLink(launcher, link, true)
        throw e
    }
    val onPath = env("PATH").orEmpty().split(':').any { it.isNotBlank() && Path.of(it).normalize() == bin }
    output.row(LinkResult(link.toString(), changed, onPath, shell))
    if (!remove && !onPath && shell == null) output.progress(tr("cli.addPath", bin, "PATH") + "    ·    install-cli --shell bash|zsh|fish")
}

internal fun userLink(launcher: Path, link: Path, remove: Boolean): Boolean {
    require(launcher.isAbsolute && link.isAbsolute)
    val marker = link.resolveSibling(".apk-shelf-cli-owner")
    if (link.exists(NOFOLLOW_LINKS)) {
        if (!link.isSymbolicLink() || Files.readSymbolicLink(link) != launcher) {
            throw Failure(6, tr("app.apkShelfCouldntOpen", link))
        }
        if (!marker.isRegularFile(NOFOLLOW_LINKS) || marker.readText() != launcher.toString()) {
            if (remove) throw Failure(6, tr("app.apkShelfCouldntOpen", link))
            return false
        }
        if (remove) {
            link.deleteExisting()
            marker.deleteExisting()
        }
        return remove
    }
    if (remove) return false
    require(launcher.isRegularFile() && launcher.isExecutable())
    link.parent.createDirectories()
    marker.writeText(launcher.toString(), options = arrayOf(CREATE_NEW))
    try { Files.createSymbolicLink(link, launcher) }
    catch (e: Exception) { marker.deleteIfExists(); throw e }
    return true
}

internal fun shellPath(home: Path, shell: String, remove: Boolean) {
    val config = home.resolve(when (shell) {
        "bash" -> ".bashrc"
        "zsh" -> ".zshrc"
        "fish" -> ".config/fish/conf.d/apk-shelf.fish"
        else -> invalid("--shell")
    })
    val line = if (shell == "fish") $$"fish_add_path --path --append \"$HOME/.local/bin\""
        else $$"case \":$PATH:\" in *\":$HOME/.local/bin:\"*) ;; *) export PATH=\"$PATH:$HOME/.local/bin\" ;; esac"
    val block = "\n# >>> APK Shelf CLI >>>\n$line\n# <<< APK Shelf CLI <<<\n"
    if (config.isSymbolicLink()) throw Failure(6, tr("app.apkShelfCouldntOpen", config))
    val old = if (config.exists()) config.readBytes().decodeToString(throwOnInvalidSequence = true) else ""
    if (remove) {
        if (block !in old) return
        if (old == block && shell == "fish") config.deleteExisting()
        else config.writeText(old.replaceFirst(block, ""), options = arrayOf(TRUNCATE_EXISTING, WRITE))
    } else if (block !in old) {
        if ("# >>> APK Shelf CLI >>>" in old || (shell == "fish" && old.isNotEmpty()))
            throw Failure(6, tr("app.apkShelfCouldntOpen", config))
        config.parent.createDirectories()
        config.writeText(block, options = arrayOf(CREATE, APPEND))
    }
}

private fun windowsIntegration(folder: Path, remove: Boolean): String {
    if (';' in folder.toString() || '%' in folder.toString()) invalid("PATH")
    val script = requireNotNull(Invocation::class.java.getResourceAsStream("/com/smushytaco/apkshelf/path.ps1"))
        .bufferedReader().use { it.readText() }
    val command = Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
    val tool = Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe")
    val process = ProcessBuilder(tool.toString(), "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden",
        "-EncodedCommand", command).apply {
        environment().keys.removeIf { it.startsWith("APK_SHELF_") }
        environment()["APK_SHELF_CLI_FOLDER"] = folder.toString()
        environment()["APK_SHELF_CLI_ACTION"] = if (remove) "remove" else "add"
        redirectError(ProcessBuilder.Redirect.DISCARD)
    }.start()
    try {
        if (!process.waitFor(15, TimeUnit.SECONDS) || process.exitValue() != 0) throw Failure(6, tr("app.actionFailed"))
        return process.inputStream.bufferedReader().readText().trim()
    } finally { if (process.isAlive) process.destroyForcibly() }
}
