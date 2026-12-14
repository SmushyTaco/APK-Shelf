package com.smushytaco.apkshelf

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal data class VersionHint(val code: Long, val name: String)

// This client has no Play session, credentials, cookies or download handlers.
internal object VersionHistory {
    @Serializable private data class Result(val info: Info, @Serializable(with = Entries::class) val list: List<Entry>)
    @Serializable private data class Info(val status: String)
    @Serializable private data class Entry(@SerialName("package") val pkg: String, val file: FileInfo)
    @Serializable private data class FileInfo(val vercode: Long, val malware: Scan, val vername: String? = null)
    @Serializable private data class Scan(val rank: String)
    // A malformed version must not hide valid siblings in the same response.
    private object Entries : kotlinx.serialization.KSerializer<List<Entry>> {
        private val delegate = kotlinx.serialization.builtins.ListSerializer(Entry.serializer())
        override val descriptor = delegate.descriptor
        override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: List<Entry>) =
            delegate.serialize(encoder, value)
        override fun deserialize(decoder: kotlinx.serialization.encoding.Decoder): List<Entry> {
            val source = decoder as JsonDecoder
            return source.decodeJsonElement().jsonArray.mapNotNull {
                try { source.json.decodeFromJsonElement<Entry>(it) }
                catch (_: SerializationException) { null }
            }
        }
    }
    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder().followRedirects(false)
        .callTimeout(12, TimeUnit.SECONDS).build()

    suspend fun lookup(pkg: String, io: CoroutineDispatcher): List<VersionHint> = withContext(io) {
        require(pkg.matches(Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*")))
        val request = Request.Builder()
            .url("https://ws75.aptoide.com/api/7/listAppVersions?package_name=$pkg&limit=50&aab=true&store_names=apps")
            .header("User-Agent", "APK-Shelf/1.0")
            .header("Accept", "application/json").build()
        client.newCall(request).execute().use { response ->
            check(response.isSuccessful)
            val limit = 2 * 1024 * 1024
            val data = response.body.byteStream().readNBytes(limit + 1)
            check(data.size <= limit)
            parse(pkg, data.decodeToString())
        }
    }

    fun parse(pkg: String, response: String): List<VersionHint> {
        (val info, val list) = json.decodeFromString<Result>(response)
        check(info.status == "OK")
        return list.mapNotNull { (val pkg1 = pkg, val file) ->
            if (pkg1 != pkg || file.malware.rank != "TRUSTED") return@mapNotNull null
            val code = file.vercode
            if (code !in 1L..2_100_000_000L) return@mapNotNull null
            val name = file.vername.orEmpty()
                .filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim().take(80)
            VersionHint(code, name)
        }.distinctBy { it.code }.sortedByDescending { it.code }.take(50)
    }
}
