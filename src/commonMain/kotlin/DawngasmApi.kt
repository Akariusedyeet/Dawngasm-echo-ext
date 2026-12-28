package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.models.EchoError
import dev.brahmkshatriya.echo.models.asException
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.encodeURLQueryComponent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

internal class DawngasmApi(
    private val http: HttpClient,
    private val baseUrl: String = BASE_URL,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun search(
        text: String? = null,
        tags: List<String> = emptyList(),
        excludeTags: List<String> = emptyList(),
        hosts: Set<String> = SUPPORTED_HOSTS.toSet(),
        excludeHosts: Set<String> = emptySet(),
        author: String? = null,
        subreddit: String? = null,
        kind: String? = null,
        sort: String = "top",
        window: String = "all",
        showDeleted: String = "0",
        limit: Int = 30,
        page: Int = 1,
        after: String? = null,
    ): DawngasmSearchResponse {
        val effectiveSort = if (sort == "relevance" && text.isNullOrBlank()) "top" else sort
        val url = buildUrl(
            path = "/search",
            params = buildSearchParams(
                text = text,
                tags = tags,
                excludeTags = excludeTags,
                hosts = hosts,
                excludeHosts = excludeHosts,
                author = author,
                subreddit = subreddit,
                kind = kind,
                sort = effectiveSort,
                window = window,
                showDeleted = showDeleted,
                facets = false,
                limit = limit,
                page = page,
                after = after,
            ),
        )
        val body = fetchOk(url)
        return parseSearchResponse(json.parseToJsonElement(body).jsonObject)
    }

    suspend fun quickSearch(
        text: String? = null,
        tags: List<String> = emptyList(),
        excludeTags: List<String> = emptyList(),
        hosts: Set<String> = SUPPORTED_HOSTS.toSet(),
        excludeHosts: Set<String> = emptySet(),
        author: String? = null,
        subreddit: String? = null,
        kind: String? = null,
        sort: String? = null,
        window: String = "all",
        showDeleted: String = "0",
        facets: Boolean = true,
        limit: Int = 30,
        page: Int = 1,
    ): DawngasmSearchResponse {
        val effectiveSort = when {
            sort == "relevance" && !text.isNullOrBlank() -> null // /quick defaults to relevance with text
            sort == "relevance" && text.isNullOrBlank() -> "top"
            else -> sort
        }
        val params = buildSearchParams(
            text = text,
            tags = tags,
            excludeTags = excludeTags,
            hosts = hosts,
            excludeHosts = excludeHosts,
            author = author,
            subreddit = subreddit,
            kind = kind,
            sort = effectiveSort,
            window = window,
            showDeleted = showDeleted,
            facets = facets,
            limit = limit,
            page = page,
            after = null,
        )
        val url = buildUrl("/quick", params)
        val response = http.get(url) {
            header("User-Agent", API_USER_AGENT)
            header("Accept", "application/json")
        }
        val body = response.bodyAsText()
        if (response.status.value == 503) {
            return search(
                text = text,
                tags = tags,
                excludeTags = excludeTags,
                hosts = hosts,
                excludeHosts = excludeHosts,
                author = author,
                subreddit = subreddit,
                kind = kind,
                sort = sort ?: if (!text.isNullOrBlank()) "relevance" else "top",
                window = window,
                showDeleted = showDeleted,
                limit = limit,
                page = page,
            )
        }
        if (response.status.value !in 200..299) {
            throw apiError(response.status.value, body)
        }
        return parseSearchResponse(json.parseToJsonElement(body).jsonObject)
    }

    suspend fun suggest(query: String): List<DawngasmSuggestion> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val url = buildUrl("/suggest", mapOf("q" to trimmed))
        val response = http.get(url) {
            header("User-Agent", API_USER_AGENT)
            header("Accept", "application/json")
        }
        if (response.status.value == 503) return emptyList()
        val body = response.bodyAsText()
        if (response.status.value !in 200..299) {
            throw apiError(response.status.value, body)
        }
        return json.decodeFromString<DawngasmSuggestResponse>(body).suggestions
    }

    suspend fun post(id: String): DawngasmPostDetail {
        val safeId = id.trim().encodeURLQueryComponent()
        val body = fetchOk("$baseUrl/post/$safeId")
        return json.decodeFromString<DawngasmPostDetail>(body)
    }

    suspend fun similar(postId: String, limit: Int = 20): List<DawngasmSimilarPost> {
        val url = buildUrl(
            "/similar",
            mapOf(
                "post_id" to postId.trim(),
                "limit" to limit.coerceIn(1, 100).toString(),
            ),
        )
        val response = http.get(url) {
            header("User-Agent", API_USER_AGENT)
            header("Accept", "application/json")
        }
        if (response.status.value == 404 || response.status.value == 503) {
            return emptyList()
        }
        val body = response.bodyAsText()
        if (response.status.value !in 200..299) {
            throw apiError(response.status.value, body)
        }
        return json.decodeFromString<DawngasmSimilarResponse>(body).posts
    }

    suspend fun tags(prefix: String? = null, limit: Int = 30): List<DawngasmTagEntry> {
        val params = buildMap {
            if (!prefix.isNullOrBlank()) put("prefix", prefix.trim())
            put("limit", limit.coerceIn(1, 1000).toString())
        }
        val body = fetchOk(buildUrl("/tags", params))
        return json.decodeFromString<DawngasmTagsResponse>(body).tags
    }

    suspend fun authors(prefix: String? = null, limit: Int = 30): List<DawngasmAuthorEntry> {
        val params = buildMap {
            if (!prefix.isNullOrBlank()) put("prefix", prefix.trim())
            put("limit", limit.coerceIn(1, 1000).toString())
        }
        val body = fetchOk(buildUrl("/authors", params))
        return json.decodeFromString<DawngasmAuthorsResponse>(body).authors
    }

    suspend fun authorHitRates(limit: Int = 50, minPosts: Int = 20): List<DawngasmAuthorHitRate> {
        val params = mapOf(
            "by" to "author",
            "min" to minPosts.coerceAtLeast(1).toString(),
            "limit" to limit.coerceIn(1, 500).toString(),
        )
        val response = http.get(buildUrl("/analytics/hit-rate", params)) {
            header("User-Agent", API_USER_AGENT)
            header("Accept", "application/json")
        }
        if (response.status.value == 503 || response.status.value == 404) {
            return emptyList()
        }
        val body = response.bodyAsText()
        if (response.status.value !in 200..299) {
            throw apiError(response.status.value, body)
        }
        return parseAuthorHitRateResponse(json.parseToJsonElement(body).jsonObject)
    }

    suspend fun subreddits(prefix: String? = null, limit: Int = 50): List<DawngasmSubredditEntry> {
        val params = buildMap {
            if (!prefix.isNullOrBlank()) put("prefix", prefix.trim())
            put("limit", limit.coerceIn(1, 1000).toString())
            put("pretty", "0")
        }
        val body = fetchOk(buildUrl("/subreddits", params))
        return json.decodeFromString<DawngasmSubredditsResponse>(body).subreddits
    }

    private suspend fun fetchOk(url: String): String {
        val response = http.get(url) {
            header("User-Agent", API_USER_AGENT)
            header("Accept", "application/json")
        }
        val body = response.bodyAsText()
        if (response.status.value !in 200..299) {
            throw apiError(response.status.value, body)
        }
        return body
    }

    private fun apiError(status: Int, body: String): Exception {
        val message = runCatching {
            json.parseToJsonElement(body).jsonObject["error"]?.toString()?.trim('"')
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Dawngasm API returned HTTP $status"
        return when (status) {
            429 -> EchoError.RateLimited().asException()
            404 -> EchoError.Custom("not_found", message).asException()
            else -> EchoError.Custom("http_$status", message).asException()
        }
    }

    private fun buildSearchParams(
        text: String?,
        tags: List<String>,
        excludeTags: List<String>,
        hosts: Set<String>,
        excludeHosts: Set<String>,
        author: String?,
        subreddit: String?,
        kind: String?,
        sort: String?,
        window: String,
        showDeleted: String,
        facets: Boolean,
        limit: Int,
        page: Int,
        after: String?,
    ): Map<String, String> = buildMap {
        val activeHosts = hosts.filter { it in SUPPORTED_HOSTS }.ifEmpty { SUPPORTED_HOSTS }
        put("hosts", activeHosts.joinToString(","))
        val cleanExcludeHosts = excludeHosts.filter { it in SUPPORTED_HOSTS }
        if (cleanExcludeHosts.isNotEmpty()) {
            put("excludeHosts", cleanExcludeHosts.joinToString(","))
        }
        if (!text.isNullOrBlank()) put("text", text.trim())
        if (tags.isNotEmpty()) {
            put("tags", tags.distinct().joinToString(",") { it.replace(",", "\\,") })
        }
        if (excludeTags.isNotEmpty()) {
            put("excludeTags", excludeTags.distinct().joinToString(",") { it.replace(",", "\\,") })
        }
        if (!author.isNullOrBlank()) put("author", author.trim())
        if (!subreddit.isNullOrBlank()) put("subreddit", subreddit.trim())
        if (kind == "title" || kind == "flair") put("kind", kind)
        if (!sort.isNullOrBlank()) put("sort", sort)
        if (window.isNotBlank() && window != "all") put("window", window)
        if (showDeleted == "1" || showDeleted == "only") put("showDeleted", showDeleted)
        if (facets) put("facets", "1")
        put("limit", limit.coerceIn(1, 1000).toString())
        if (!after.isNullOrBlank()) {
            put("after", after)
        } else if (page > 1) {
            put("page", page.toString())
        }
        put("pretty", "0")
    }

    private fun buildUrl(path: String, params: Map<String, String>): String {
        if (params.isEmpty()) return "$baseUrl$path"
        val query = params.entries.joinToString("&") { (key, value) ->
            "${key.encodeURLQueryComponent()}=${value.encodeURLQueryComponent()}"
        }
        return "$baseUrl$path?$query"
    }

    companion object {
        const val BASE_URL = "https://dawngasm.dawnusedyeet.workers.dev"
        private const val API_USER_AGENT = "DawngasmEchoExtension/1.0"
    }
}
