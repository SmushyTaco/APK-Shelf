package com.smushytaco.apkshelf

import com.aurora.gplayapi.PlayClient
import com.aurora.gplayapi.PlayEndpoints
import com.aurora.gplayapi.PlayException
import com.aurora.gplayapi.device.DeviceRegistry
import com.aurora.gplayapi.model.AppFile
import com.aurora.gplayapi.model.Delivery
import com.aurora.gplayapi.model.DeliveryEncryption
import com.aurora.gplayapi.net.HttpMethod
import com.aurora.gplayapi.net.HttpResponse
import com.aurora.gplayapi.net.PlayRequest
import com.aurora.gplayapi.session.AuthenticatedSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.*

class VersionCheckTest {
    private val base = AppFile(name = "base.apk", url = "https://example.org/base.apk")
    private val hints = (10L downTo 1L).map { VersionHint(it, "v$it") }
    private fun delivery(code: Long) = Delivery(versionCode = code, files = listOf(base))

    @Test fun onlyExactUsableReleasesAppear() = runBlocking {
        val progress = mutableListOf<Int>()
        (val confirmed, val incomplete) = checkDeliveries(hints, { index, _ -> progress.add(index) }) { code ->
            when (code) {
                9L -> delivery(10)
                8L -> delivery(0)
                7L -> delivery(code).copy(forwardLocked = true)
                6L -> delivery(code).copy(encryption = DeliveryEncryption())
                5L -> delivery(code).copy(files = emptyList())
                4L -> delivery(code).copy(files = listOf(base, AppFile(name = "config.apk", type = AppFile.Type.SPLIT)))
                3L -> throw PlayException.AppNotSupported(2)
                2L -> throw PlayException.AppNotPurchased(3)
                else -> delivery(code)
            }
        }
        assertEquals(listOf(10L, 1L), confirmed.map { it.code })
        assertEquals((1..10).toList(), progress)
        assertFalse(incomplete)
    }

    @Test fun rateLimitStopsRequestsAndKeepsConfirmedResults() = runBlocking {
        val calls = mutableListOf<Long>()
        (val confirmed, val incomplete) = checkDeliveries(hints, { _, _ -> }) {
            calls.add(it)
            if (it == 9L) throw PlayException.RateLimited()
            delivery(it)
        }
        assertEquals(listOf(10L, 9L), calls)
        assertEquals(hints.take(1), confirmed)
        assertTrue(incomplete)
    }

    @Test fun cancellationIsNotAnUnavailableVersion() {
        assertThrows(CancellationException::class.java) {
            runBlocking { checkDeliveries(hints, { _, _ -> }) { throw CancellationException() } }
        }
    }

    @Test fun signedInLookupOnlySendsDeliveryGet() {
        val requests = mutableListOf<PlayRequest>()
        val session = AuthenticatedSession(email = "test@example.org", authToken = "test",
            device = DeviceRegistry.default, locale = Locale.US, gsfId = "12345",
            deviceConfigToken = "test", checkinConsistencyToken = "test")
        val transport = readOnlyDelivery { request ->
            requests.add(request)
            HttpResponse(404, byteArrayOf())
        }
        val client = PlayClient(transport, { session })
        assertThrows(PlayException.NotFound::class.java) {
            runBlocking { client.delivery.resolveDelivery("com.example.app", 42, 1) }
        }
        (val method, val url, val query) = requests.single()
        assertEquals(HttpMethod.GET, method)
        assertEquals(PlayEndpoints.DELIVERY_URL, url)
        assertEquals("42", query["vc"])
        assertFalse("dtok" in query)
    }
}
