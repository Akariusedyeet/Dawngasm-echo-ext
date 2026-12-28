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
        hosts: Set<String> = SUPPORTED_HOSTS.toSet(),
        author: String? = null,
        subreddit: String? = null,
        sort: String = "top",
        window: String = "all",
        limit: Int = 30,
        page: Int = 1,
        after: String? = null,
    ): DawngasmSearchResponse {
        val url = buildUrl(
            path = "/search",
            params = buildSearchParams(
                text = text,
                tags = tags,
                hosts = hosts,
                author = author,
                subreddit = subreddit,
                sort = sort,
                window = window,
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
        hosts: Set<String> = SUPPORTED_HOSTS.toSet(),
        author: String? = null,
        subreddit: String? = null,
        sort: String? = null,
        window: String = "all",
        limit: Int = 30,
        page: Int = 1,
    ): DawngasmSearchResponse {
        val params = buildSearchParams(
            text = text,
            tags = tags,
            hosts = hosts,
            author = author,
            subreddit = subreddit,
            sort = sort,
            window = window,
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
                hosts = hosts,
                author = author,
                subreddit = subreddit,
                sort = sort ?: if (!text.isNullOrBlank()) "relevance" else "top",
                window = window,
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
        hosts: Set<String>,
        author: String?,
        subreddit: String?,
        sort: String?,
        window: String,
        limit: Int,
        page: Int,
        after: String?,
    ): Map<String, String> = buildMap {
        val activeHosts = hosts.filter { it in SUPPORTED_HOSTS }.ifEmpty { SUPPORTED_HOSTS }
        put("hosts", activeHosts.joinToString(","))
        if (!text.isNullOrBlank()) put("text", text.trim())
        if (tags.isNotEmpty()) {
            put("tags", tags.joinToString(",") { it.replace(",", "\\,") })
        }
        if (!author.isNullOrBlank()) put("author", author.trim())
        if (!subreddit.isNullOrBlank()) put("subreddit", subreddit.trim())
        if (!sort.isNullOrBlank()) put("sort", sort)
        if (window.isNotBlank() && window != "all") put("window", window)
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
