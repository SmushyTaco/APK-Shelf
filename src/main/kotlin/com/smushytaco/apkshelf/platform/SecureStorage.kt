package com.smushytaco.apkshelf.platform

import com.smushytaco.apkshelf.tr
import java.lang.foreign.*
import java.lang.invoke.MethodHandle
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.*
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class VaultUnavailable(cause: Throwable? = null) :
    IllegalStateException(tr("profiles.vaultUnavailable"), cause)

internal interface KeyVault {
    fun available(): Boolean
    fun put(id: String, key: ByteArray)
    fun get(id: String): ByteArray
    fun remove(id: String)
}

internal const val serviceId = "com.smushytaco.apkshelf"
internal fun nativeLibrary(name: String) = SymbolLookup.libraryLookup(name, Arena.global())
internal fun SymbolLookup.function(symbol: String, result: MemoryLayout?, vararg arguments: MemoryLayout): MethodHandle {
    val descriptor = if (result == null) FunctionDescriptor.ofVoid(*arguments) else FunctionDescriptor.of(result, *arguments)
    return Linker.nativeLinker().downcallHandle(findOrThrow(symbol), descriptor)
}

// Store a random key in the OS vault. The session stays encrypted on disk, even for large profiles.
// Updating a session reuses the key with a fresh IV so a failed atomic rename leaves the old file usable.
internal class SecureStorage(private val vault: () -> KeyVault) {
    companion object {
        val system = SecureStorage {
            when (DesktopPlatform.current) {
                DesktopPlatform.MAC -> MacKeychain
                DesktopPlatform.LINUX -> LinuxSecrets
                DesktopPlatform.WINDOWS -> error("Windows uses DPAPI")
            }
        }
        private val header = "APKK1".encodeToByteArray()
        private val random = SecureRandom()
        fun recognizes(bytes: ByteArray) = bytes.take(header.size).toByteArray().contentEquals(header)
    }

    private fun <T> access(block: (KeyVault) -> T): T = try {
        block(vault())
    } catch (e: LinkageError) {
        throw VaultUnavailable(e)
    } catch (e: Exception) {
        throw VaultUnavailable(e)
    }

    fun available() = try { access { it.available() } } catch (_: IllegalStateException) { false }

    private fun prefix(bytes: ByteArray): ByteArray {
        require(recognizes(bytes) && bytes.size >= header.size + 16 + 12 + 16) { tr("profiles.unrecognizedProfileFormat") }
        return bytes.copyOf(header.size + 16)
    }

    private fun id(prefix: ByteArray): String = ByteBuffer.wrap(prefix).position(header.size).let {
        UUID(it.long, it.long).toString()
    }

    private fun transform(mode: Int, name: String, key: ByteArray, prefix: ByteArray, iv: ByteArray, input: ByteArray): ByteArray {
        require(key.size == 32)
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            updateAAD(prefix)
            updateAAD(name.lowercase().encodeToByteArray())
            doFinal(input)
        }
    }

    fun create(name: String, plain: ByteArray, publish: (ByteArray) -> Unit): ByteArray {
        val key = ByteArray(32).also(random::nextBytes)
        val prefix = header + ByteArray(16).also(random::nextBytes)
        val iv = ByteArray(12).also(random::nextBytes)
        try {
            val bytes = prefix + iv + transform(Cipher.ENCRYPT_MODE, name, key, prefix, iv, plain)
            access { it.put(id(prefix), key) }
            try {
                // Verify that this desktop can read the new item before committing the profile.
                access { store ->
                    val checkKey = store.get(id(prefix))
                    try { check(key.contentEquals(checkKey)) } finally { checkKey.fill(0) }
                }
                publish(bytes)
            } catch (e: Exception) {
                try { access { it.remove(id(prefix)) } } catch (cleanup: Exception) { e.addSuppressed(cleanup) }
                throw e
            }
            return bytes
        } finally { key.fill(0) }
    }

    fun open(name: String, bytes: ByteArray): ByteArray {
        val prefix = prefix(bytes)
        val start = prefix.size + 12
        return access {
            val key = it.get(id(prefix))
            try {
                transform(Cipher.DECRYPT_MODE, name, key, prefix, bytes.copyOfRange(prefix.size, start),
                    bytes.copyOfRange(start, bytes.size))
            } finally { key.fill(0) }
        }
    }

    fun update(name: String, original: ByteArray, plain: ByteArray): ByteArray {
        val prefix = prefix(original)
        val iv = ByteArray(12).also(random::nextBytes)
        return access {
            val key = it.get(id(prefix))
            try { prefix + iv + transform(Cipher.ENCRYPT_MODE, name, key, prefix, iv, plain) }
            finally { key.fill(0) }
        }
    }

    fun remove(name: String, bytes: ByteArray) {
        // Verify the binding before acting on a key ID from a file.
        open(name, bytes).fill(0)
        access { it.remove(id(prefix(bytes))) }
    }
}
