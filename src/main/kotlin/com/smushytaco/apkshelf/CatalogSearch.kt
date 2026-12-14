package com.smushytaco.apkshelf

import com.aurora.gplayapi.api.SearchApi
import com.aurora.gplayapi.model.App
import com.aurora.gplayapi.model.BundleCursor
import com.aurora.gplayapi.model.StreamBundle
import com.aurora.gplayapi.net.HttpEngine
import com.aurora.gplayapi.web.WebClient
import com.aurora.gplayapi.web.WebPlayClient
import com.aurora.gplayapi.web.WebSearchApi
import java.util.*

internal class SearchPage(val apps: List<App>, val next: (suspend () -> SearchPage)?)

// Account search can return a short featured group and unrelated recommendations.
// Use Play's public catalog for discovery, keeping the active account for app-specific calls.
internal fun catalogSearch(engine: HttpEngine, locale: Locale): CatalogSearch {
    val web = WebPlayClient(engine, locale)
    // gplayapi 4.0.0 recognizes some pages by the literal section heading "Apps".
    // Retry empty localized pages with English headings, preserving country and localized app metadata.
    val fallback = if (locale.language == "en") null else
        WebSearchApi(WebClient(engine) { Locale.of("en", locale.country) }, web.apps)
    return CatalogSearch(web.search, fallback)
}

internal class CatalogSearch(private val primary: SearchApi, private val fallback: SearchApi? = null) {
    suspend fun search(query: String): SearchPage = page(query, primary, null, emptySet(), emptySet())

    private suspend fun page(
        query: String, source: SearchApi, cursor: BundleCursor?, seen: Set<String>, used: Set<String>
    ): SearchPage {
        // Work on copies so a canceled or failed request leaves the previous page retryable.
        val packages = seen.toMutableSet()
        val tokens = used.toMutableSet()
        var api = source
        var current = cursor
        repeat(3) {
            val token = current
            if (token != null) tokens.add(token.nextPageUrl)
            suspend fun fetch(): StreamBundle = if (token == null) api.results(query) else api.next(query, token)
            var result = fetch()
            if (fallback != null && api !== fallback && result.clusters.all { it.apps.isEmpty() }) {
                api = fallback
                result = fetch()
            }
            val apps = result.clusters.flatMap { it.apps }.filter {
                it.packageName.isNotBlank() && packages.add(it.packageName)
            }
            val next = result.next?.takeIf { it.nextPageUrl.isNotBlank() && it.nextPageUrl !in tokens }
                ?: return SearchPage(apps, null)
            if (apps.isNotEmpty()) {
                return SearchPage(apps) { page(query, api, next, packages, tokens) }
            }
            // Skip overlapping pages, but bound the work if Play keeps sending duplicates.
            current = next
        }
        return SearchPage(emptyList(), null)
    }
}
