package com.smushytaco.apkshelf.platform

import com.smushytaco.apkshelf.WindowsFolders
import java.nio.file.Path
import kotlin.io.path.*

internal enum class DesktopPlatform(val adbName: String) {
    WINDOWS("adb.exe"), MAC("adb"), LINUX("adb");

    companion object {
        val current = when (val os = System.getProperty("os.name")) {
            "Mac OS X", "Darwin" -> MAC
            "Linux" -> LINUX
            else -> if (os.startsWith("Windows")) WINDOWS else error("Unsupported desktop: $os")
        }
    }
}

internal class PlatformDirectories(
    private val os: DesktopPlatform = DesktopPlatform.current,
    private val home: Path = Path.of(System.getProperty("user.home")),
    private val env: Map<String, String> = System.getenv()
) {
    private fun absolute(key: String) = env[key]?.let { runCatching { Path.of(it) }.getOrNull() }?.takeIf(Path::isAbsolute)

    val data: Path get() = (env["APK_SHELF_HOME"]?.takeIf(String::isNotBlank)?.let(Path::of) ?: when (os) {
        DesktopPlatform.WINDOWS -> (absolute("LOCALAPPDATA") ?: home).resolve("APK Shelf")
        DesktopPlatform.MAC -> home.resolve("Library/Application Support/APK Shelf")
        DesktopPlatform.LINUX -> (absolute("XDG_DATA_HOME") ?: home.resolve(".local/share")).resolve("apk-shelf")
    }).toAbsolutePath().normalize()

    // user-dirs.dirs is shell syntax. Read just the quoted assignment, never execute it.
    private fun xdgDownloads(): Path? {
        val config = (absolute("XDG_CONFIG_HOME") ?: home.resolve(".config")).resolve("user-dirs.dirs")
        val assignment = Regex("""^\s*XDG_DOWNLOAD_DIR\s*=\s*"((?:\\.|[^"\\])*)"\s*(?:#.*)?$""")
        val raw = config.useLines { lines -> lines.firstNotNullOfOrNull { assignment.matchEntire(it)?.groupValues?.get(1) } }
            ?: return null
        val value = raw.replace(Regex("""\\(.)""")) { it.groupValues[1] }
        return when {
            value == $$"$HOME" -> home
            value.startsWith($$"$HOME/") -> home.resolve(value.drop(6))
            else -> Path.of(value).takeIf(Path::isAbsolute)
        }
    }

    fun downloads(): Path? {
        val custom = try {
            when (os) {
                DesktopPlatform.WINDOWS -> WindowsFolders.downloads()?.toPath()
                DesktopPlatform.MAC -> MacFolders.downloads()
                DesktopPlatform.LINUX -> xdgDownloads()
            }
        } catch (_: Exception) { null } catch (_: LinkageError) { null }
        return listOfNotNull(custom, home.resolve("Downloads"), home).firstOrNull { it.isDirectory() }
    }

    fun validAdb(file: Path): Boolean =
        file.isAbsolute && file.name.equals(os.adbName, ignoreCase = os == DesktopPlatform.WINDOWS) &&
            file.isRegularFile() && (os == DesktopPlatform.WINDOWS || file.isExecutable())

    fun adb(): String {
        val sdks = listOfNotNull(absolute("ANDROID_HOME"), absolute("ANDROID_SDK_ROOT")) + when (os) {
            DesktopPlatform.WINDOWS -> listOfNotNull(absolute("LOCALAPPDATA")?.resolve("Android/Sdk"),
                absolute("ProgramFiles(x86)")?.resolve("Android/android-sdk"))
            DesktopPlatform.MAC -> listOf(home.resolve("Library/Android/sdk"))
            DesktopPlatform.LINUX -> listOf(home.resolve("Android/Sdk"), home.resolve("Android/sdk"), Path.of("/usr/lib/android-sdk"))
        }
        val bins = sdks.map { it.resolve("platform-tools") } + when (os) {
            DesktopPlatform.MAC -> listOf(Path.of("/opt/homebrew/bin"), Path.of("/usr/local/bin"))
            DesktopPlatform.LINUX -> listOf(Path.of("/usr/bin"), Path.of("/usr/local/bin"))
            DesktopPlatform.WINDOWS -> emptyList()
        }
        return bins.map { it.resolve(os.adbName) }.firstOrNull(::validAdb)?.toString() ?: "adb"
    }
}
