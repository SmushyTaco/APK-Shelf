package com.smushytaco.apkshelf

import com.aurora.gplayapi.PlayClient
import com.aurora.gplayapi.PlayEndpoints
import com.aurora.gplayapi.PlayException
import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.engine.OkHttpEngine
import com.aurora.gplayapi.model.App
import com.aurora.gplayapi.model.AppFile
import com.aurora.gplayapi.model.Delivery
import com.aurora.gplayapi.model.Restriction
import com.aurora.gplayapi.net.HttpEngine
import com.aurora.gplayapi.net.HttpMethod
import com.aurora.gplayapi.session.AuthenticatedSession
import com.aurora.gplayapi.session.DefaultPlaySessions
import com.aurora.gplayapi.session.SessionFactory
import com.aurora.gplayapi.session.TokenType
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import java.net.URI
import java.nio.file.Files
import java.time.Duration
import java.util.*
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.time.Duration.Companion.milliseconds

class PlayStore(deviceId: String? = null, val locale: Locale = Locale.getDefault(), additionalLocales: List<Locale> = emptyList()) {
    private val device = deviceId?.let { requireNotNull(DeviceRegistry.byId(it)) { tr("store.unknownDevice", it) } }
        ?: DeviceRegistry.default
    private val engine = OkHttpEngine(OkHttpClient.Builder().callTimeout(Duration.ofSeconds(90)).build())
    private val catalog = catalogSearch(engine, locale)
    val target = PlayTarget(device.id, (listOf(locale) + additionalLocales).distinct())
    private val extras = target.languages.drop(1)
    private val anonymous = PlayClient(engine, DefaultPlaySessions(engine, device, locale, additionalLocales = extras))
    private var account: PlayClient? = null
    private val client get() = account ?: anonymous
    val profile get() = device.id
    internal var savedProfile: SavedProfile? = null
    var session: AuthenticatedSession? = null
        private set
    val email get() = session?.email

    suspend fun signIn(address: String, token: String, type: TokenType = TokenType.AAS) {
        useSession(authenticate(address, token, type, validate = type == TokenType.AUTH))
    }

    internal suspend fun reconnect(previous: AuthenticatedSession): AuthenticatedSession {
        // Additional split languages only affect the request headers.
        if (previous.device.id == profile && previous.locale == locale) return previous.copy(additionalLocales = extras)
        val renewal = previous.aasToken?.takeIf { it.isNotBlank() }
        val type = if (renewal == null) TokenType.AUTH else TokenType.AAS
        return authenticate(previous.email, renewal ?: previous.authToken, type, validate = true)
    }

    private suspend fun authenticate(
        address: String, token: String, type: TokenType, validate: Boolean
    ): AuthenticatedSession {
        require(address.isNotBlank() && token.isNotBlank()) { tr("common.enterToken") }
        val factory = SessionFactory(engine)
        val candidate = try {
            factory.authenticate(address.trim(), token.trim(), type, device, locale, additionalLocales = extras)
        } catch (_: PlayException.Unauthorized) {
            error(tr("store.googlePlayRejectedTheSign"))
        }
        if (validate) {
            require(factory.validate(candidate)) {
                if (type == TokenType.AUTH) tr("store.thePlayAccessTokenCould")
                else tr("store.googlePlayCouldnTValidate", playDevice(profile))
            }
        }
        return candidate
    }
    internal fun useSession(value: AuthenticatedSession) {
        require(value.device.id == profile) { tr("store.thePlaySessionIsFor") }
        require(value.locale == locale && value.additionalLocales == extras) { tr("store.thePlaySessionHasDifferent") }
        session = value
        account = PlayClient(engine, { value })
    }
    suspend fun restore(value: AuthenticatedSession) {
        if (SessionFactory(engine).validate(value)) useSession(value)
        else signIn(value.email, requireNotNull(value.aasToken?.takeIf { it.isNotBlank() }) {
            tr("store.theSavedGooglePlayAccess")
        })
    }

    internal suspend fun search(query: String) = catalog.search(query)
    suspend fun details(packages: List<String>) = packages.distinct().chunked(50).flatMap { client.apps.details(it) }
    suspend fun details(pkg: String) = client.apps.details(pkg)
    suspend fun purchases(offset: Int = 0) = client.library.purchaseHistory(offset)
    // Update checks may need a different device. Never change the active or saved profile here.
    internal suspend fun forTarget(request: PlayTarget): PlayStore {
        if (request == target) return this
        val next = PlayStore(request.deviceId, request.languages.first(), request.languages.drop(1))
        session?.let { next.useSession(next.reconnect(it)) }
        return next
    }

    internal suspend fun checkVersions(pkg: String, history: List<VersionHint>, progress: (Int, Int) -> Unit): VersionCheck {
        (val packageName, val offerType, val versionCode, val versionName) = details(pkg)
        require(packageName == pkg)
        val candidates = (listOf(VersionHint(versionCode, versionName)) + history)
            .filter { it.code > 0 }.distinctBy { it.code }.sortedByDescending { it.code }
        val api = session?.let { signed ->
            PlayClient(readOnlyDelivery(engine), { signed }).delivery
        } ?: anonymous.delivery
        return checkDeliveries(candidates, progress) { code ->
            api.resolveDelivery(pkg, code, offerType)
        }
    }

    internal suspend fun download(
        library: Library, pkg: String, io: CoroutineDispatcher, code: Long? = null, control: Transfer = Transfer(),
        beforeImport: suspend () -> Unit = {}, progress: (() -> String) -> Unit = {}
    ): Release = withContext(io) {
        control.checkpoint()
        (val developerName, val displayName, val offerType, val versionCode) = details(pkg)
        control.checkpoint()
        val version = code ?: versionCode
        val delivery = client.delivery.resolveDelivery(pkg, version, offerType)
        requireDelivery(delivery.versionCode == 0L || delivery.versionCode == version) {
            tr("store.googlePlayReturnedCode", delivery.versionCode.toString(), version.toString())
        }
        delivery.validateFiles()
        val files = delivery.files
        val cookies = delivery.downloadAuthCookies.joinToString("; ") { (val name, val value) -> "$name=$value" }
        val stage = Files.createTempDirectory(library.root, ".delivery-")
        try {
            var completed = 0L
            val total = if (files.all { it.size > 0 }) files.sumOf { it.size } else null
            val paths = files.mapIndexed { index, part ->
                control.checkpoint()
                val path = stage.resolve(part.name)
                requireDelivery(!path.exists()) { tr("store.duplicateDeliveryFilename") }
                progress { tr("downloads.part", index + 1, files.size, part.name) }
                val uri = URI.create(part.url)
                completed += receiveFile(path, part.size, completed, total, index == files.lastIndex, control, io) { offset ->
                    requestFile(uri, cookies, offset, io)
                }
                control.checkpoint()
                verifyDelivery(path, part)
                path
            }
            control.checkpoint()
            beforeImport()
            progress { tr("downloads.adding", displayName) }
            library.importFiles(paths, pkg to version, target, developerName).single()
        } finally { stage.toFile().deleteRecursively() }
    }
}

// gplayapi 4 normally posts acquire/purchase before a signed-in delivery. During a
// lookup allow only its read-only delivery GET, which Play can answer for owned apps.
internal fun readOnlyDelivery(engine: HttpEngine) = HttpEngine { request ->
    if (request.method == HttpMethod.GET && request.url == PlayEndpoints.DELIVERY_URL) {
        engine.execute(request)
    } else com.aurora.gplayapi.net.HttpResponse(405, byteArrayOf())
}

private val playFileName = Regex("[A-Za-z0-9_.-]+\\.(apk|obb)")

private fun Delivery.validateFiles() {
    requireDelivery(encryption == null && !forwardLocked) { tr("store.playRequiresProtectedInstallationFor") }
    requireDelivery(files.count { it.type == AppFile.Type.BASE } == 1) { tr("store.playDidNotSupplyA") }
    val names = mutableSetOf<String>()
    for ((val name, val url) in files) {
        requireDelivery(playFileName.matches(name)) { tr("store.invalidPlayFilename") }
        requireDelivery(names.add(name.lowercase())) { tr("store.duplicateDeliveryFilename") }
        val uri = URI.create(url)
        requireDelivery(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank()) { tr("store.expectedASecureDeliveryUrl") }
    }
}

internal data class VersionCheck(val confirmed: List<VersionHint>, val incomplete: Boolean)

internal suspend fun checkDeliveries(
    candidates: List<VersionHint>,
    progress: (Int, Int) -> Unit,
    resolve: suspend (Long) -> Delivery
): VersionCheck {
    val confirmed = mutableListOf<VersionHint>()
    for ([index, hint] in candidates.withIndex()) {
        currentCoroutineContext().ensureActive()
        progress(index + 1, candidates.size)
        val delivery = try {
            withTimeoutOrNull(12_000.milliseconds) { resolve(hint.code) } ?: return VersionCheck(confirmed, true)
        } catch (e: PlayException) {
            when (e) {
                is PlayException.AppNotSupported, is PlayException.AppNotPurchased, is PlayException.NotFound,
                is PlayException.AppRemoved, is PlayException.NoFilesAvailable -> continue
                else -> return VersionCheck(confirmed, true)
            }
        } catch (_: java.io.IOException) {
            return VersionCheck(confirmed, true)
        }
        // A missing served code can be checked against the manifest only after downloading.
        if (delivery.versionCode <= 0 || delivery.versionCode != hint.code) continue
        try { delivery.validateFiles() } catch (_: IllegalArgumentException) { continue }
        confirmed.add(hint)
    }
    return VersionCheck(confirmed, false)
}

internal fun latestReleases(releases: List<Release>) =
    releases.groupBy { it.pkg }.mapValues { [_, entries] -> entries.maxBy { it.code } }

internal fun availableUpdates(latest: Map<String, Release>, offers: List<App>) = offers.filter { (val packageName, val restriction, val versionCode) ->
    val archived = latest[packageName] ?: return@filter false
    restriction == Restriction.AVAILABLE && versionCode > archived.code
}

internal fun verifyDelivery(path: java.nio.file.Path, file: AppFile) {
    requireDelivery(file.size <= 0 || path.fileSize() == file.size) { tr("store.incompleteDownload", file.name) }
    val expected = file.sha256.ifBlank { file.sha1 }
    if (expected.isNotBlank()) {
        val algorithm = if (file.sha256.isBlank()) "SHA-1" else "SHA-256"
        requireDelivery(digest(path, algorithm).equals(expected, true)) { tr("store.checksumMismatch", file.name) }
    }
}
