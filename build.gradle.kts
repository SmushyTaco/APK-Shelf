import org.gradle.api.artifacts.type.ArtifactTypeDefinition.ARTIFACT_TYPE_ATTRIBUTE
import java.io.ByteArrayOutputStream
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.plugin.serialization)
    application
}

group = "com.smushytaco"
version = "1.0.1"
repositories { mavenCentral() }
val javaVersion = libs.versions.java.get().toInt()
kotlin { jvmToolchain(javaVersion) }

tasks.named<UpdateDaemonJvm>("updateDaemonJvm") {
    languageVersion.set(JavaLanguageVersion.of(libs.versions.gradleJava.get().toInt()))
    // Use locally installed JDKs, including the one selected in CI.
    toolchainPlatforms.set(emptySet())
}

val host = when (val os = System.getProperty("os.name")) {
    "Mac OS X", "Darwin" -> "macos"
    "Linux" -> "linux"
    else -> if (os.startsWith("Windows")) "windows" else error("Unsupported OS: $os")
}
val cpu = when (val arch = System.getProperty("os.arch")) {
    "amd64", "x86_64" -> "x64"
    "aarch64", "arm64" -> "arm64"
    else -> error("Unsupported JVM architecture: $arch")
}
require(host != "windows" || cpu == "x64") { "Use an x64 JDK on Windows." }
val fxClassifier = when (host) {
    "windows" -> "win"
    "macos" -> "mac"
    else -> "linux"
} + if (cpu == "arm64") "-aarch64" else ""

// Aurora ships an AAR. Its JVM API and bundled device profiles are both in classes.jar.
@CacheableTransform
abstract class DesktopPlayJar : TransformAction<TransformParameters.None> {
    @get:InputArtifact
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val archive: Provider<FileSystemLocation>

    override fun transform(outputs: TransformOutputs) {
        val aar = archive.get().asFile
        FileSystems.newFileSystem(aar.toPath()).use { zip ->
            Files.copy(zip.getPath("/classes.jar"), outputs.file("${aar.nameWithoutExtension}.jar").toPath(), REPLACE_EXISTING)
        }
    }
}

configurations.matching { it.name.endsWith("Classpath") }.configureEach {
    attributes.attribute(ARTIFACT_TYPE_ATTRIBUTE, "jar")
}
dependencies {
    components.withModule(libs.gplayapi.get().module.toString()) {
        allVariants {
            attributes { attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR)) }
        }
    }
    registerTransform(DesktopPlayJar::class) {
        from.attribute(ARTIFACT_TYPE_ATTRIBUTE, "aar")
        to.attribute(ARTIFACT_TYPE_ATTRIBUTE, "jar")
    }
    implementation(libs.gplayapi)
    implementation(libs.argonlaneKotlin)
    implementation(libs.icu4j)
    implementation(libs.coroutines)
    implementation(libs.serializationJson)
    for (module in listOf(libs.javafxBase, libs.javafxGraphics, libs.javafxControls)) {
        implementation(variantOf(module) { classifier(fxClassifier) }) { isTransitive = false }
    }
    implementation(libs.sqliteJdbc)
    implementation(libs.okapiBarcode)
    implementation(libs.arscLib)
    runtimeOnly(libs.imageioWebp)
    implementation(libs.picocli)
    testImplementation(libs.junitJupiter)
    testImplementation(libs.coroutinesTest)
    testRuntimeOnly(libs.junitPlatformLauncher)
}
application {
    mainClass = "com.smushytaco.apkshelf.MainKt"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}
// Match the packaged launcher's module boundary in both development and UI tests.
val fxModules = configurations.runtimeClasspath.get().filter { it.name.startsWith("javafx-") }
abstract class JavaFxOptions : CommandLineArgumentProvider {
    @get:Classpath abstract val modules: ConfigurableFileCollection
    override fun asArguments() = listOf("--add-modules=javafx.controls",
        "--enable-native-access=javafx.graphics,ALL-UNNAMED", "--module-path", modules.asPath)
}
fun fxOptions() = objects.newInstance<JavaFxOptions>().also { it.modules.from(fxModules) }
tasks.named<JavaExec>("run") {
    classpath = classpath.minus(fxModules)
    jvmArgumentProviders.add(fxOptions())
}
tasks.test {
    classpath = classpath.minus(fxModules)
    useJUnitPlatform()
    if (providers.environmentVariable("GITHUB_ACTIONS").orNull == "true") {
        // Print the active test and dump its threads before interrupting a stalled worker.
        testLogging {
            events("started", "passed", "failed", "skipped")
            showStandardStreams = true
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
        systemProperty("junit.jupiter.execution.timeout.test.method.default", "3 m")
        systemProperty("junit.jupiter.execution.timeout.threaddump.enabled", "true")
    }
    for (flag in listOf("APK_SHELF_NATIVE_TESTS", "APK_SHELF_UI_TESTS")) {
        inputs.property(flag, providers.environmentVariable(flag).orElse("false"))
    }
    jvmArgumentProviders.add(fxOptions())
    doFirst {
        (this as Test).environment("APK_SHELF_HOME", Files.createTempDirectory(temporaryDir.toPath(), "ui-smoke-").toString())
    }
}

val packageInput = tasks.register<Sync>("packageInput") {
    dependsOn(tasks.jar)
    into(layout.buildDirectory.dir("package-input"))
    from(tasks.jar)
    if (host != "windows") {
        from("README.md")
        from("docs") { into("docs") }
        from("packaging/notices") { into("notices") }
    }
    from(configurations.runtimeClasspath) { exclude("javafx-*.jar") }
    from(fxModules) { include("*-$fxClassifier.jar"); into("modules") }
}

abstract class PackageServices {
    @get:Inject abstract val exec: ExecOperations
    @get:Inject abstract val files: FileSystemOperations
}
val packaging = objects.newInstance<PackageServices>()
val jdk = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(javaVersion) }

val brand = "APK Shelf"
val appId = "com.smushytaco.apkshelf"
val appName = if (host == "linux") "apk-shelf" else brand
val bundle = if (host == "macos") "$brand.app" else appName
val versionText = version.toString()
val releaseName = "APK-Shelf-$versionText-$host-$cpu"
val dist = layout.buildDirectory.dir("distributions")
val imageDir = layout.buildDirectory.dir(host)
val image = imageDir.map { it.dir(bundle) }
val linuxIcons = layout.buildDirectory.dir("generated/branding/linux")
val launcherIcon = when (host) {
    "windows" -> layout.buildDirectory.file("generated/branding/apk-shelf.ico")
    "macos" -> layout.buildDirectory.file("generated/branding/apk-shelf.icns")
    else -> linuxIcons.map { it.file("512x512.png") }
}
fun JavaExec.configureIconRenderer() {
    dependsOn(packageInput)
    javaLauncher.set(jdk)
    classpath = sourceSets.main.get().runtimeClasspath.filter { !it.name.startsWith("javafx-") }
    mainClass.set("com.smushytaco.apkshelf.DesktopIconRenderer")
    val modules = layout.buildDirectory.dir("package-input/modules")
    inputs.dir(modules)
    jvmArgs("--module-path", modules.get().asFile.absolutePath, "--add-modules=javafx.controls",
        "--enable-native-access=javafx.graphics")
}
val renderLinuxIcons = tasks.register<JavaExec>("renderLinuxIcons") {
    configureIconRenderer()
    args("--linux", linuxIcons.get().asFile.absolutePath)
    outputs.dir(linuxIcons)
}
val renderIcon = if (host == "linux") {
    tasks.register("renderIcon") { dependsOn(renderLinuxIcons) }
} else {
    tasks.register<JavaExec>("renderIcon") {
        configureIconRenderer()
        args(launcherIcon.get().asFile.absolutePath)
        outputs.file(launcherIcon)
    }
}

val packager = jdk.map { it.metadata.installationPath.file(if (host == "windows") "bin/jpackage.exe" else "bin/jpackage").asFile }
val signingIdentity = providers.environmentVariable("APK_SHELF_MAC_IDENTITY")
val signingKeychain = providers.environmentVariable("APK_SHELF_MAC_KEYCHAIN")
val notaryProfile = providers.environmentVariable("APK_SHELF_NOTARY_PROFILE")
val macSign = if (host == "macos" && signingIdentity.isPresent) buildList {
    addAll(listOf("--mac-sign", "--mac-signing-key-user-name", signingIdentity.get()))
    signingKeychain.orNull?.let { addAll(listOf("--mac-signing-keychain", it)) }
} else emptyList()

val packageDesktop = tasks.register("packageDesktop") {
    group = "distribution"
    description = "Build the native $host $cpu desktop image with bundled Java and JavaFX."
    dependsOn(packageInput, renderIcon)
    val consoleLauncher = file("packaging/cli.properties")
    val entryPoint = application.mainClass.get()
    val jarName = tasks.jar.get().archiveFileName.get()
    val inputDir = packageInput.get().destinationDir
    val destination = imageDir.get().asFile
    val target = image.get().asFile
    val windows = host == "windows"
    val services = packaging
    val tool = packager.get()
    val extra = when (host) {
        "windows" -> listOf("--add-launcher", "apk-shelf=$consoleLauncher")
        "macos" -> listOf("--mac-package-identifier", appId, "--mac-package-name", brand,
            "--add-launcher", "apk-shelf=$consoleLauncher") + macSign
        else -> emptyList()
    }
    val arguments = listOf("--type", "app-image", "--name", appName, "--input", inputDir.absolutePath,
        "--main-jar", jarName, "--main-class", entryPoint, "--icon", launcherIcon.get().asFile.absolutePath,
        "--app-version", versionText, "--vendor", "SmushyTaco",
        "--add-modules", "java.se,jdk.httpserver,jdk.crypto.ec,jdk.unsupported,jdk.charsets,jdk.localedata,jdk.zipfs",
        "--java-options", $$"--module-path=\"$APPDIR/modules\"",
        "--java-options", "--add-modules=javafx.controls",
        "--java-options", "--enable-native-access=javafx.graphics,ALL-UNNAMED") + extra
    val guides = file("docs")
    val readme = file("README.md")
    val notices = file("packaging/notices")
    inputs.files(readme, guides, notices, consoleLauncher, launcherIcon)
    inputs.dir(inputDir)
    inputs.property("arguments", arguments)
    inputs.property("version", versionText)
    inputs.property("mainClass", entryPoint)
    inputs.property("platform", "$host-$cpu")
    inputs.property("macSign", macSign)
    inputs.property("jdkVersion", jdk.map { it.metadata.javaRuntimeVersion })
    outputs.dir(image)
    doLast {
        destination.mkdirs()
        val stage = if (windows) Files.createTempDirectory("apk-shelf-").toFile()
            else Files.createTempDirectory(destination.toPath(), "stage-").toFile()
        try {
            services.exec.exec {
                commandLine(tool, "--dest", stage)
                args(arguments)
            }
            val built = stage.resolve(target.name)
            // Move the native image intact. Copying its tree can lose executable modes or framework symlinks.
            check(built.isDirectory)
            if (windows) services.files.sync {
                from(built)
                from(readme)
                into(target)
                into("docs") { from(guides) }
                into("notices") { from(notices) }
            } else {
                services.files.delete { delete(target) }
                Files.move(built.toPath(), target.toPath())
            }
        } finally { stage.deleteRecursively() }
    }
}

for ((os, label) in mapOf("windows" to "Windows", "linux" to "Linux", "macos" to "MacOS")) {
    tasks.register("package$label") {
        group = "distribution"
        description = "Build the $label application image on $label."
        if (os == host) dependsOn(packageDesktop)
        else {
            val message = "Build this format on $os (current host: $host)."
            doLast { error(message) }
        }
    }
}

// Installed helpers run before the JVM is available. Generate their resources from the UI catalogs.
val installerText = layout.buildDirectory.dir("generated/installer")
val installerTools = sourceSets.create("installerTools")
val generateInstallerText = tasks.register<JavaExec>("generateInstallerText") {
    classpath = installerTools.runtimeClasspath
    mainClass.set("com.smushytaco.apkshelf.packaging.InstallerResourcesKt")
    val lang = file("src/main/resources/com/smushytaco/apkshelf/lang")
    val templates = file("packaging")
    val output = installerText.get().asFile
    inputs.dir(lang)
    inputs.dir(templates)
    inputs.property("appId", appId)
    outputs.dir(output)
    args(lang, templates, output, appId)
}

tasks.test { inputs.files(generateInstallerText) }

val packageAptTranslations = tasks.register<Zip>("packageAptTranslations") {
    group = "distribution"
    description = "Create the APT repository translation indexes for the DEB."
    dependsOn(generateInstallerText)
    from(installerText.map { it.dir("linux/i18n") }) { into("i18n") }
    archiveFileName.set(if (host == "linux") "$releaseName.apt-i18n.zip" else "apk-shelf.apt-i18n.zip")
    destinationDirectory.set(if (host == "linux") dist else layout.buildDirectory.dir("installer-preview"))
}

fun linuxBundle(task: String, format: String) = tasks.register<Exec>(task) {
    group = "distribution"
    if (host == "linux") dependsOn(packageDesktop)
    val output = dist.get().file("$releaseName.$format").asFile
    val script = file("packaging/linux/package.sh")
    val svg = file("src/main/resources/com/smushytaco/apkshelf/mark.svg")
    inputs.files(script, svg)
    inputs.files(generateInstallerText)
    if (format == "deb") dependsOn(packageAptTranslations)
    if (host == "linux") inputs.files(image, linuxIcons)
    outputs.file(output)
    if (host != "linux") doFirst { error("Build this format on Linux.") }
    commandLine("bash", script, format, image.get().asFile, linuxIcons.get().asFile, svg, output, versionText, installerText.get().asFile)
}

val portable = when (host) {
    "windows" -> {
        tasks.register<Zip>("packagePortable") {
            group = "distribution"
            dependsOn(packageDesktop)
            from(image) { into(bundle) }
            archiveFileName.set("$releaseName.zip")
            destinationDirectory.set(dist)
        }
    }
    "linux" -> {
        linuxBundle("packagePortable", "tar.gz")
    }
    else -> {
        tasks.register<Exec>("packagePortable") {
            group = "distribution"
            dependsOn(packageDesktop)
            val archive = dist.get().file("$releaseName.zip").asFile
            inputs.dir(image)
            outputs.file(archive)
            doFirst { archive.parentFile.mkdirs() }
            workingDir(imageDir)
            commandLine("ditto", "-c", "-k", "--keepParent", bundle, archive)
        }
    }
}

fun installer(type: String, options: List<String>) = tasks.register("package" + type.replaceFirstChar(Char::uppercase)) {
    group = "distribution"
    dependsOn(packageDesktop)
    val output = dist.get().file("$releaseName.$type").asFile
    inputs.dir(image)
    inputs.file(launcherIcon)
    val ops = packaging.exec
    val tool = packager.get()
    val applicationImage = image.get().asFile
    val copier = packaging.files
    val arguments = listOf("--type", type, "--name", appName,
        "--app-version", versionText, "--vendor", "SmushyTaco") + options
    val pathComponent = file("packaging/windows/user-path.xml")
    val wizard = file("packaging/windows/wizard.xml.in")
    val bridge = file("packaging/windows/language.c")
    val generated = installerText.get().asFile.resolve("windows")
    val compiler = providers.environmentVariable("APK_SHELF_MINGW_CC").orElse("gcc").get()
    if (type == "msi") {
        inputs.files(pathComponent, wizard, bridge, generateInstallerText)
        inputs.property("compiler", compiler)
    }
    inputs.property("installerJdk", jdk.map { it.metadata.javaRuntimeVersion })
    inputs.property("arguments", arguments)
    outputs.file(output)
    doLast {
        val stage = Files.createTempDirectory("apk-shelf-$type-").toFile()
        try {
            val payload = if (type == "msi") stage.resolve(applicationImage.name) else applicationImage
            if (type == "msi") {
                // With --app-image jpackage forgets the secondary launcher's shortcut preferences.
                // Keep the console files, but advertise only the GUI for shortcut creation.
                copier.copy { from(applicationImage); into(payload) }
                val state = payload.resolve("app/.jpackage.xml")
                state.writeText(state.readText().replace(Regex("""<add-launcher name="apk-shelf"[^>]*></add-launcher>"""), ""))
                // Use the active JDK’s product template to preserve its upgrade logic.
                val bin = tool.parentFile
                ops.exec {
                    commandLine(bin.resolve("jimage.exe"), "extract", "--dir", stage,
                        "--include", "glob:**/main.wxs", bin.parentFile.resolve("lib/modules"))
                }
                val native = stage.resolve("language.dll")
                ops.exec {
                    commandLine(compiler, "-std=c11", "-m64", "-Os", "-Werror", "-Wall", "-finput-charset=UTF-8",
                        "-shared", "-nostdlib", "-Wl,--entry,0", "-Wl,--no-insert-timestamp", "-I", generated,
                        bridge, "-o", native, "-lmsi", "-lkernel32")
                }
                val ui = wizard.readText().replace("@DLL@", native.absolutePath.replace("&", "&amp;").replace("\"", "&quot;"))
                val base = stage.resolve("jdk.jpackage/jdk/jpackage/internal/resources/main.wxs").readText()
                fun String.swap(marker: String, value: String): String {
                    check(contains(marker)) { "Unexpected jpackage template: $marker" }
                    return replaceFirst(marker, value)
                }
                // Own all visible UI while preserving jpackage's Upgrade, Feature and execute sequence.
                stage.resolve("main.wxs").writeText(base
                    .swap("</Feature>", pathComponent.readText() + "\n</Feature>")
                    .swap("<ComponentGroupRef Id=\"FragmentOsCondition\"/>", "")
                    .swap("!(loc.MainFeatureTitle)", "APK Shelf")
                    .swap("<UIRef Id=\"JpUI\"/>", ui))
            }
            ops.exec {
                commandLine(tool, "--dest", stage)
                args(arguments)
                args("--app-image", payload)
                if (type == "msi") args("--resource-dir", stage)
            }
            output.parentFile.mkdirs()
            val file = stage.listFiles()!!.single { it.extension == type }
            Files.copy(file.toPath(), output.toPath(), REPLACE_EXISTING)
        } finally { stage.deleteRecursively() }
    }
}
val macInstallerIdentity = providers.environmentVariable("APK_SHELF_INSTALLER_IDENTITY")
fun installerHelper(task: String, target: String, source: String, suffix: String) = tasks.register(task) {
    group = "distribution"
    val helper = installerText.get().asFile.resolve(source)
    val output = if (host == target) dist.get().file("$releaseName.$suffix.sh").asFile
        else layout.buildDirectory.file("installer-preview/$source").get().asFile
    inputs.files(generateInstallerText)
    outputs.file(output)
    doLast {
        output.parentFile.mkdirs()
        Files.copy(helper.toPath(), output.toPath(), REPLACE_EXISTING)
        output.setExecutable(true, false)
    }
}

val pkgHelper = installerHelper("packagePkgHelper", "macos", "open-installer.sh", "pkg-language")
val macUninstaller = installerHelper("packageMacUninstaller", "macos", "uninstall.sh", "uninstall")
if (host == "macos") {
    portable.configure { dependsOn(macUninstaller) }
}
val packagePkg = tasks.register<Exec>("packagePkg") {
    group = "distribution"
    description = "Build a macOS installer with an optional command-line link."
    if (host == "macos") {
        dependsOn(packageDesktop, pkgHelper, macUninstaller)
        inputs.dir(image)
        inputs.dir("packaging/macos")
        inputs.files(generateInstallerText)
        inputs.property("installerIdentity", macInstallerIdentity.orElse(""))
        inputs.property("keychain", signingKeychain.orElse(""))
        val output = dist.get().file("$releaseName.pkg").asFile
        outputs.file(output)
        commandLine("bash", file("packaging/macos/package.sh"), image.get().asFile, output, versionText, installerText.get().asFile)
    } else doFirst { error("Build PKG on macOS.") }
}
val installers = when (host) {
    "windows" -> listOf(installer("msi", listOf("--win-menu", "--win-shortcut", "--win-shortcut-prompt", "--win-per-user-install",
        "--win-upgrade-uuid", "ed44bf2d-0a63-4f81-906d-b4200c09f8a2")))
    "macos" -> listOf(packagePkg, installer("dmg", listOf("--mac-package-identifier", appId) + macSign).also {
        it.configure { dependsOn(macUninstaller) }
    })
    else -> listOf(linuxBundle("packageDeb", "deb"), linuxBundle("packageRpm", "rpm"))
}
tasks.register("packageInstaller") {
    group = "distribution"
    dependsOn(installers)
}

if (host == "macos") for (type in listOf("Dmg", "Pkg")) tasks.register("notarize$type") {
    group = "distribution"
    description = "Submit a signed $type to Apple and staple the accepted ticket."
    dependsOn("package$type")
    val archive = dist.get().file("$releaseName.${type.lowercase()}").asFile
    val signed = macSign.isNotEmpty() && (type != "Pkg" || macInstallerIdentity.isPresent)
    val profile = notaryProfile
    val keychain = signingKeychain
    val ops = packaging.exec
    doLast {
        require(signed && profile.isPresent) {
            "Configure the app signing identity, notary profile and, for PKG, APK_SHELF_INSTALLER_IDENTITY."
        }
        val result = ByteArrayOutputStream()
        ops.exec {
            commandLine("xcrun", "notarytool", "submit", archive, "--keychain-profile", profile.get(),
                "--wait", "--output-format", "plist")
            keychain.orNull?.let { args("--keychain", it) }
            standardOutput = result
        }
        val status = ByteArrayOutputStream()
        ops.exec {
            commandLine("/usr/bin/plutil", "-extract", "status", "raw", "-o", "-", "-")
            standardInput = result.toByteArray().inputStream()
            standardOutput = status
        }
        check(status.toString(Charsets.UTF_8).trim() == "Accepted") { result.toString(Charsets.UTF_8) }
        for (action in listOf("staple", "validate")) ops.exec {
            commandLine("xcrun", "stapler", action, archive)
        }
    }
}

val appImage = linuxBundle("packageAppImage", "AppImage")
val flatpakHelper = installerHelper("packageFlatpakHelper", "linux", "flatpak-cli.sh", "flatpak-cli")
val flatpak = linuxBundle("packageFlatpak", "flatpak").apply {
    if (host == "linux") configure { dependsOn(flatpakHelper) }
}
tasks.register("packageAll") {
    group = "distribution"
    dependsOn(portable, "packageInstaller")
    if (host == "linux") dependsOn(appImage, flatpak)
}
