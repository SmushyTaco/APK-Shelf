package com.smushytaco.apkshelf.platform

import java.util.concurrent.*

/**
 * Bound the caller's wait even if a native provider ignores cancellation.
 * Only the worker owns the native resources. Never free them on timeout.
 */
internal class VaultCall {
    private companion object {
        val workers = ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS, SynchronousQueue(),
            Thread.ofPlatform().daemon().name("apk-shelf-keyring-", 0).factory())
    }

    private var cancel: (() -> Unit)? = null
    @Volatile private var expired = false

    fun <T> cancellable(signal: () -> Unit, work: () -> T): T {
        synchronized(this) {
            check(!expired)
            cancel = signal
        }
        return try { work() } finally {
            // Wait for any outstanding signal before releasing the GCancellable.
            synchronized(this) { cancel = null }
        }
    }

    fun <T> run(timeoutMillis: Long, discard: (T) -> Unit = {}, work: () -> T): T {
        val result = CompletableFuture<T>()
        workers.execute {
            try {
                val value = work()
                if (!result.complete(value)) discard(value)
            } catch (failure: Throwable) {
                result.completeExceptionally(failure)
            }
        }
        try {
            return result.orTimeout(timeoutMillis, TimeUnit.MILLISECONDS).join()
        } catch (e: CompletionException) {
            if (e.cause is TimeoutException) {
                expired = true
                // Cancellation invokes native signal handlers, which can themselves block.
                Thread.ofPlatform().daemon().name("apk-shelf-keyring-cancel").start {
                    synchronized(this) {
                        cancel?.invoke()
                    }
                }
            }
            throw e
        }
    }
}
