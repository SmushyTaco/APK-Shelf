package com.smushytaco.apkshelf

import java.io.File
import java.lang.foreign.*
import java.lang.foreign.MemorySegment.NULL
import java.lang.foreign.ValueLayout.*
import java.lang.invoke.MethodHandle
import java.nio.file.Path
import kotlin.text.Charsets.UTF_16LE

// Keep the system DLLs loaded for as long as their downcall handles are cached.
private fun systemLibrary(name: String): SymbolLookup {
    val root = System.getenv("SystemRoot") ?: error(tr("windows.windowsSystemDirectoryUnavailable"))
    return SymbolLookup.libraryLookup(Path.of(root, "System32", name), Arena.global())
}

private fun SymbolLookup.bind(name: String, descriptor: FunctionDescriptor): MethodHandle =
    Linker.nativeLinker().downcallHandle(findOrThrow(name), descriptor)

internal fun broadcastEnvironmentChange() = Arena.ofConfined().use { arena ->
    val send = systemLibrary("user32.dll").bind("SendMessageTimeoutW",
        FunctionDescriptor.of(java.lang.foreign.ValueLayout.JAVA_LONG, ADDRESS, JAVA_INT,
            java.lang.foreign.ValueLayout.JAVA_LONG, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS))
    // HWND_BROADCAST, WM_SETTINGCHANGE, SMTO_ABORTIFHUNG
    send.invoke(MemorySegment.ofAddress(0xffffL), 0x1a, 0L, arena.allocateFrom("Environment", UTF_16LE), 2, 1000, NULL)
    Unit
}

internal object WindowsFolders {
    private const val FOLDERID_DOWNLOADS = "{374DE290-123F-4565-9164-39C4925E467B}"
    private val ole = systemLibrary("ole32.dll")
    private val parseGuid = ole.bind("CLSIDFromString", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS))
    private val free = ole.bind("CoTaskMemFree", FunctionDescriptor.ofVoid(ADDRESS))
    private val length = systemLibrary("kernel32.dll").bind("lstrlenW", FunctionDescriptor.of(JAVA_INT, ADDRESS))
    private val knownFolder = systemLibrary("shell32.dll").bind(
        "SHGetKnownFolderPath", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, ADDRESS)
    )

    fun downloads(): File? = Arena.ofConfined().use { arena ->
        val id = arena.allocate(16, 4)
        val text = arena.allocateFrom(FOLDERID_DOWNLOADS, UTF_16LE)
        if ((parseGuid.invokeExact(text, id) as Int) != 0) return null

        val output = arena.allocate(ADDRESS)
        val status = knownFolder.invokeExact(id, 0, NULL, output) as Int
        val path = output.get(ADDRESS, 0)
        if (path == NULL) return null
        try {
            if (status != 0) return null
            val chars = length.invokeExact(path) as Int
            File(path.reinterpret((chars + 1L) * 2).getString(0, UTF_16LE))
        } finally {
            // The shell owns the allocation contract even when it returns a failed HRESULT.
            free.invoke(path)
        }
    }
}

internal object WindowsDpapi {
    // Current user only. Never set CRYPTPROTECT_LOCAL_MACHINE.
    private const val CRYPTPROTECT_UI_FORBIDDEN = 1
    private val crypt = systemLibrary("crypt32.dll")
    // Both APIs take the same native types. The second argument is an input description
    // for protection and an optional output pointer for unprotection, which we omit.
    private val signature = FunctionDescriptor.of(
        JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, ADDRESS
    )
    private val encrypt = crypt.bind("CryptProtectData", signature)
    private val decrypt = crypt.bind("CryptUnprotectData", signature)
    private val free = systemLibrary("kernel32.dll").bind("LocalFree", FunctionDescriptor.of(ADDRESS, ADDRESS))

    // Windows x64 DATA_BLOB contains a DWORD byte count and a pointer aligned to 8 bytes.
    private val blob = MemoryLayout.structLayout(
        JAVA_INT, MemoryLayout.paddingLayout(4), ADDRESS.withName("pbData")
    )
    private val dataOffset = blob.byteOffset(MemoryLayout.PathElement.groupElement("pbData"))

    fun protect(data: ByteArray, entropy: ByteArray): ByteArray = transform(data, entropy, protect = true)
    fun unprotect(data: ByteArray, entropy: ByteArray): ByteArray = transform(data, entropy, protect = false)

    private fun Arena.copyOf(bytes: ByteArray): MemorySegment =
        allocate(bytes.size.toLong()).copyFrom(MemorySegment.ofArray(bytes))

    private fun Arena.blobFor(bytes: MemorySegment): MemorySegment = allocate(blob).apply {
        set(JAVA_INT, 0, Math.toIntExact(bytes.byteSize()))
        set(ADDRESS, dataOffset, bytes)
    }

    private fun transform(data: ByteArray, entropy: ByteArray, protect: Boolean): ByteArray =
        Arena.ofConfined().use { arena ->
            val operation = if (protect) encrypt else decrypt
            val description = if (protect) arena.allocateFrom("APK Shelf", UTF_16LE) else NULL
            val context = arena.blobFor(arena.copyOf(entropy))
            val output = arena.allocate(blob)
            val source = arena.copyOf(data)
            try {
                val ok = operation.invokeExact(
                    arena.blobFor(source), description, context, NULL, NULL, CRYPTPROTECT_UI_FORBIDDEN, output
                ) as Int
                check(ok != 0) {
                    tr("windows.windowsCouldnTProtectOr")
                }
                readAndFree(output)
            } finally {
                source.fill(0)
            }
        }

    // DPAPI allocates this buffer separately from the arena and it can contain plaintext.
    private fun readAndFree(output: MemorySegment): ByteArray {
        val pointer = output.get(ADDRESS, dataOffset)
        check(pointer != NULL) { tr("windows.windowsReturnedAnEmptyProfile") }
        try {
            val result = pointer.reinterpret(Integer.toUnsignedLong(output.get(JAVA_INT, 0)))
            return try { result.toArray(JAVA_BYTE) } finally { result.fill(0) }
        } finally {
            free.invoke(pointer)
        }
    }
}
