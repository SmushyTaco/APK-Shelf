package com.smushytaco.apkshelf

import com.aurora.gplayapi.api.SearchApi
import com.aurora.gplayapi.api.SearchSuggestion
import com.aurora.gplayapi.model.App
import com.aurora.gplayapi.model.BundleCursor
import com.aurora.gplayapi.model.StreamBundle
import com.aurora.gplayapi.model.StreamCluster
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.IOException

class CatalogSearchTest {
    private class Pages(val fetch: (String, String?) -> StreamBundle) : SearchApi {
        override suspend fun results(query: String) = fetch(query, null)
        override suspend fun next(query: String, cursor: BundleCursor) = fetch(query, cursor.nextPageUrl)
        override suspend fun suggestions(query: String): List<SearchSuggestion> = error("Unexpected suggestions")
    }

    private fun bundle(next: String?, vararg names: String) = StreamBundle(
        id = "catalog", clusters = listOf(StreamCluster(id = "apps", apps = names.map { App(packageName = it) })),
        next = next?.let { BundleCursor("catalog", it) }
    )

    @Test fun followsTheOriginalQueryAndKeepsPlayOrderWithoutDuplicates() = runBlocking {
        val search = CatalogSearch(Pages { query, token ->
            if (query == "other") bundle(null, "other")
            else {
                assertEquals("music", query)
                when (token) {
                    null -> bundle("page2", "first", "second", "first", "")
                    "page2" -> bundle("page3", "second")
                    "page3" -> bundle(null, "third", "first", "fourth")
                    else -> error("Unexpected token")
                }
            }
        })
        val first = search.search("music")
        assertEquals(listOf("first", "second"), first.apps.map { it.packageName })
        assertNull(search.search("other").next)
        val more = requireNotNull(first.next)()
        assertEquals(listOf("third", "fourth"), more.apps.map { it.packageName })
        assertNull(more.next)
    }

    @Test fun repeatedTokensEndPaginationEvenWhenPlayReturnsANewApp() = runBlocking {
        val search = CatalogSearch(Pages { _, token ->
            when (token) {
                null -> bundle("a", "one")
                "a" -> bundle("b", "two")
                else -> bundle("a", "three")
            }
        })
        val second = requireNotNull(search.search("test").next)()
        val last = requireNotNull(second.next)()
        assertEquals("three", last.apps.single().packageName)
        assertNull(last.next)
    }

    @Test fun localizedEmptyContinuationRetriesWithTheSameTokenAndStaysOnTheWorkingSource() = runBlocking {
        val search = CatalogSearch(Pages { _, token ->
            when (token) {
                null -> bundle("a", "one")
                "a" -> bundle(null)
                else -> error("Should continue on fallback")
            }
        }, Pages { query, token ->
            assertEquals("musique", query)
            when (token) {
                "a" -> bundle("b", "one", "two")
                "b" -> bundle(null, "three")
                else -> error("Lost the continuation")
            }
        })
        val second = requireNotNull(search.search("musique").next)()
        assertEquals("two", second.apps.single().packageName)
        assertEquals("three", requireNotNull(second.next)().apps.single().packageName)
    }

    @Test fun failedLoadCanRetryAndDuplicateOnlyPagesAreBounded() = runBlocking {
        var calls = 0
        val search = CatalogSearch(Pages { _, token ->
            if (token == null) bundle("start", "one")
            else if (++calls == 1) throw IOException("Temporary failure")
            else bundle("page$calls", "one")
        })
        val load = requireNotNull(search.search("test").next)
        val failure = runCatching { load() }.exceptionOrNull()
        assertTrue(failure is IOException)
        val result = load()
        assertTrue(result.apps.isEmpty())
        assertNull(result.next)
        assertEquals(4, calls)
    }
}
