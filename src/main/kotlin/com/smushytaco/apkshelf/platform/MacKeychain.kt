package com.smushytaco.apkshelf.platform

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.*
import java.nio.file.Path

private fun framework(name: String) = nativeLibrary("/System/Library/Frameworks/$name.framework/$name")
private val cf by lazy { framework("CoreFoundation") }
private const val UTF8 = 0x08000100
private fun SymbolLookup.constant(symbol: String): MemorySegment =
    findOrThrow(symbol).reinterpret(ADDRESS.byteSize()).get(ADDRESS, 0)

internal object MacFolders {
    private val directories = framework("Foundation").function("NSSearchPathForDirectoriesInDomains",
        ADDRESS, JAVA_LONG, JAVA_LONG, JAVA_BYTE)
    private val count = cf.function("CFArrayGetCount", JAVA_LONG, ADDRESS)
    private val at = cf.function("CFArrayGetValueAtIndex", ADDRESS, ADDRESS, JAVA_LONG)
    private val copy = cf.function("CFStringGetCString", JAVA_BYTE, ADDRESS, ADDRESS, JAVA_LONG, JAVA_INT)

    fun downloads(): Path? = Arena.ofConfined().use { arena ->
        // NSDownloadsDirectory, NSUserDomainMask, expandTilde
        val paths = directories.invokeExact(15L, 1L, 1.toByte()) as MemorySegment
        if (paths == NULL || (count.invokeExact(paths) as Long) == 0L) return null
        val first = at.invokeExact(paths, 0L) as MemorySegment
        val buffer = arena.allocate(4096)
        if ((copy.invokeExact(first, buffer, buffer.byteSize(), UTF8) as Byte).toInt() == 0) return null
        Path.of(buffer.getString(0))
    }
}

internal object MacKeychain : KeyVault {
    private val security = framework("Security")
    private val create = cf.function("CFDictionaryCreateMutable", ADDRESS, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS)
    private val set = cf.function("CFDictionarySetValue", null, ADDRESS, ADDRESS, ADDRESS)
    private val string = cf.function("CFStringCreateWithCString", ADDRESS, ADDRESS, ADDRESS, JAVA_INT)
    private val data = cf.function("CFDataCreate", ADDRESS, ADDRESS, ADDRESS, JAVA_LONG)
    private val size = cf.function("CFDataGetLength", JAVA_LONG, ADDRESS)
    private val pointer = cf.function("CFDataGetBytePtr", ADDRESS, ADDRESS)
    private val release = cf.function("CFRelease", null, ADDRESS)
    private val add = security.function("SecItemAdd", JAVA_INT, ADDRESS, ADDRESS)
    private val find = security.function("SecItemCopyMatching", JAVA_INT, ADDRESS, ADDRESS)
    private val delete = security.function("SecItemDelete", JAVA_INT, ADDRESS)
    override fun available() = true

    private fun <T> query(id: String, action: (Arena, MemorySegment) -> T): T = Arena.ofConfined().use { arena ->
        val owned = mutableListOf<MemorySegment>()
        fun text(s: String) = (string.invokeExact(NULL, arena.allocateFrom(s), UTF8) as MemorySegment)
            .also { check(it != NULL); owned.add(it) }
        val dict = create.invokeExact(NULL, 0L, cf.findOrThrow("kCFTypeDictionaryKeyCallBacks"),
            cf.findOrThrow("kCFTypeDictionaryValueCallBacks")) as MemorySegment
        check(dict != NULL)
        try {
            set.invoke(dict, security.constant("kSecClass"), security.constant("kSecClassGenericPassword"))
            set.invoke(dict, security.constant("kSecAttrService"), text(serviceId))
            set.invoke(dict, security.constant("kSecAttrAccount"), text(id))
            action(arena, dict)
        } finally {
            release.invoke(dict)
            for (item in owned) release.invoke(item)
        }
    }

    override fun put(id: String, key: ByteArray) = query(id) { arena, dict ->
        val bytes = arena.allocate(key.size.toLong()).copyFrom(MemorySegment.ofArray(key))
        val value = try { data.invokeExact(NULL, bytes, bytes.byteSize()) as MemorySegment } finally { bytes.fill(0) }
        check(value != NULL)
        try {
            set.invoke(dict, security.constant("kSecValueData"), value)
            check((add.invokeExact(dict, NULL) as Int) == 0)
        } finally { release.invoke(value) }
    }

    override fun get(id: String): ByteArray = query(id) { arena, dict ->
        set.invoke(dict, security.constant("kSecReturnData"), cf.constant("kCFBooleanTrue"))
        val output = arena.allocate(ADDRESS)
        check((find.invokeExact(dict, output) as Int) == 0)
        val value = output.get(ADDRESS, 0)
        check(value != NULL)
        try {
            check((size.invokeExact(value) as Long) == 32L)
            (pointer.invokeExact(value) as MemorySegment).reinterpret(32).toArray(JAVA_BYTE)
        } finally { release.invoke(value) }
    }

    override fun remove(id: String) = query(id) { _, dict ->
        check((delete.invokeExact(dict) as Int) == 0)
    }
}
