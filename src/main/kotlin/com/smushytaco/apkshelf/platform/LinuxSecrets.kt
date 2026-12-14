package com.smushytaco.apkshelf.platform

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.ValueLayout.*
import java.util.*

// libsecret's non-variadic API, called on the IO dispatcher. Neither argv nor the
// environment ever contains a key. Use the default persistent collection.
internal object LinuxSecrets : KeyVault {
    private val glib = nativeLibrary("libglib-2.0.so.0")
    private val secret = nativeLibrary("libsecret-1.so.0")
    private val create = glib.function("g_hash_table_new", ADDRESS, ADDRESS, ADDRESS)
    private val insert = glib.function("g_hash_table_insert", JAVA_INT, ADDRESS, ADDRESS, ADDRESS)
    private val release = glib.function("g_hash_table_unref", null, ADDRESS)
    private val gio = nativeLibrary("libgio-2.0.so.0")
    private val newToken = gio.function("g_cancellable_new", ADDRESS)
    private val cancel = gio.function("g_cancellable_cancel", null, ADDRESS)
    private val getService = secret.function("secret_service_get_sync", ADDRESS, JAVA_INT, ADDRESS, ADDRESS)
    private val collection = secret.function("secret_collection_for_alias_sync", ADDRESS,
        ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS)
    private val locked = secret.function("secret_collection_get_locked", JAVA_INT, ADDRESS)
    private val unref = nativeLibrary("libgobject-2.0.so.0").function("g_object_unref", null, ADDRESS)
    private val owner = gio.function("g_dbus_proxy_get_name_owner", ADDRESS, ADDRESS)
    private val free = glib.function("g_free", null, ADDRESS)
    private val store = secret.function("secret_password_storev_sync", JAVA_INT,
        ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS)
    private val lookup = secret.function("secret_password_lookupv_sync", ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS)
    private val clear = secret.function("secret_password_clearv_sync", JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS)
    private val wipe = secret.function("secret_password_free", null, ADDRESS)
    private val length = glib.function("g_utf8_strlen", JAVA_LONG, ADDRESS, JAVA_LONG)

    private fun <T> request(timeoutMillis: Long = 6000, discard: (T) -> Unit = {},
                            action: (MemorySegment) -> T): T {
        val call = VaultCall()
        return call.run(timeoutMillis, discard) {
            val token = newToken.invokeExact() as MemorySegment
            check(token != NULL)
            try {
                call.cancellable({ cancel.invoke(token) }) { action(token) }
            } finally { unref.invoke(token) }
        }
    }

    // A D-Bus owner alone says nothing about whether the user's default collection is usable.
    // Looking up its lock state does not prompt the user or create a test secret.
    override fun available(): Boolean = request(2000) { token ->
        Arena.ofConfined().use { arena ->
            // Some libsecret versions pass a null service straight through to the D-Bus alias lookup.
            val service = getService.invokeExact(0, token, NULL) as MemorySegment
            if (service == NULL) return@use false
            try {
                val proxy = collection.invokeExact(service, arena.allocateFrom("default"), 0, token, NULL) as MemorySegment
                if (proxy == NULL) return@use false
                try {
                    val name = owner.invokeExact(proxy) as MemorySegment
                    if (name == NULL) return@use false
                    free.invoke(name)
                    (locked.invokeExact(proxy) as Int) == 0
                } finally { unref.invoke(proxy) }
            } finally { unref.invoke(service) }
        }
    }

    private fun <T> attributes(id: String, action: (Arena, MemorySegment) -> T): T = Arena.ofConfined().use { arena ->
        val table = create.invokeExact(glib.findOrThrow("g_str_hash"), glib.findOrThrow("g_str_equal")) as MemorySegment
        check(table != NULL)
        try {
            insert.invoke(table, arena.allocateFrom("application"), arena.allocateFrom(serviceId))
            insert.invoke(table, arena.allocateFrom("profile"), arena.allocateFrom(id))
            action(arena, table)
        } finally { release.invoke(table) }
    }

    override fun put(id: String, key: ByteArray) {
        val encoded = Base64.getEncoder().encode(key)
        try {
            // A delayed successful write has no profile file. Remove only that new random ID.
            request(discard = { remove(id) }) { token ->
                attributes(id) { arena, table ->
                    val text = arena.allocate(encoded.size + 1L)
                    try {
                        synchronized(encoded) {
                            check(encoded[0] != 0.toByte())
                            text.copyFrom(MemorySegment.ofArray(encoded))
                        }
                        check((store.invokeExact(NULL, table, NULL, arena.allocateFrom("APK Shelf"), text, token, NULL) as Int) != 0)
                    } finally { text.fill(0) }
                }
            }
        } finally { synchronized(encoded) { encoded.fill(0) } }
    }

    override fun get(id: String): ByteArray = request<ByteArray>(discard = { it.fill(0) }) { token ->
        attributes(id) { _, table ->
            val password = lookup.invokeExact(NULL, table, token, NULL) as MemorySegment
            check(password != NULL)
            try {
                check((length.invokeExact(password, -1L) as Long) == 44L)
                val bytes = password.reinterpret(44).toArray(JAVA_BYTE)
                try { Base64.getDecoder().decode(bytes) } finally { bytes.fill(0) }
            } finally { wipe.invoke(password) }
        }
    }

    override fun remove(id: String) = request { token ->
        attributes(id) { _, table ->
            check((clear.invokeExact(NULL, table, token, NULL) as Int) != 0)
        }
    }
}
