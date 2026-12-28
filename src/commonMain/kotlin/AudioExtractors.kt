package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.models.EchoError
import dev.brahmkshatriya.echo.models.asException
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@Serializable
internal data class AudiochanClearance(
    val cookie: String = "",
    val userAgent: String = "",
)

internal data class ResolvedAudio(
    val url: String,
    val headers: Map<String, String>,
    val extension: String,
) {
    val mimeType: String?
        get() = AudioExtractors.mimeTypeForExtension(extension)
}

/**
 * Turns a soundgasm, whyp, or audiochan page URL into a directly playable stream URL.
 * Extractor logic ported from Dawngasm-Android's CommonAudioResolver.
 */
internal class AudioExtractors(
    private val http: HttpClient,
    private val clearanceProvider: suspend () -> AudiochanClearance = { AudiochanClearance() },
) {
    private val cache = LinkedHashMap<String, ResolvedAudio>()
    private val cacheMutex = Mutex()

    suspend fun resolve(host: String, pageUrl: String): ResolvedAudio {
        val cacheKey = "${host.lowercase()}|$pageUrl"
        cacheMutex.withLock {
            cache[cacheKey]?.let { return it }
        }

        val resolved = when (host.lowercase()) {
            "soundgasm" -> resolveSoundgasm(pageUrl)
            "whyp" -> resolveWhyp(pageUrl)
            "audiochan" -> resolveAudiochan(pageUrl)
            else -> throw EchoError.Custom("unsupported_host", "Unsupported audio host: $host").asException()
        }

        cacheMutex.withLock {
            if (cache.size >= MAX_CACHE_ENTRIES) {
                val oldestKey = cache.keys.firstOrNull()
                if (oldestKey != null) cache.remove(oldestKey)
            }
            cache[cacheKey] = resolved
        }
        return resolved
    }

    suspend fun clearCache() {
        cacheMutex.withLock {
            cache.clear()
        }
    }

    private suspend fun resolveSoundgasm(pageUrl: String): ResolvedAudio {
        val html = fetchHtml(pageUrl)
        val stream = parseSoundgasm(html)
            ?: throw EchoError.Custom("resolve_failed", "soundgasm did not expose a stream link").asException()
        return ResolvedAudio(
            url = stream,
            headers = browserHeaders(pageUrl),
            extension = extensionFromUrl(stream, "m4a"),
        )
    }

    private suspend fun resolveWhyp(pageUrl: String): ResolvedAudio {
        val html = fetchHtml(pageUrl)
        val stream = parseWhyp(html)
            ?: throw EchoError.Custom("resolve_failed", "whyp did not expose a stream link").asException()
        return ResolvedAudio(
            url = stream,
            headers = browserHeaders(pageUrl),
            extension = extensionFromUrl(stream, "mp3"),
        )
    }

    private suspend fun resolveAudiochan(pageUrl: String): ResolvedAudio {
        val slug = parseAudiochanSlug(pageUrl)
            ?: throw EchoError.Custom("resolve_failed", "audiochan slug not found").asException()
        val clearance = clearanceProvider()
        val clearanceCookie = clearance.cookie.trim()
        val userAgent = clearance.userAgent.ifBlank { null }
            ?: extractAudiochanUserAgent(clearanceCookie)
            ?: BROWSER_USER_AGENT

        val apiHeaders = mutableMapOf(
            "Origin" to AUDIOCHAN_ORIGIN,
            "Referer" to AUDIOCHAN_REFERER,
            "Accept" to "application/json",
        )
        if (clearanceCookie.isNotBlank()) {
            apiHeaders["Cookie"] = clearanceCookie
        }

        var (status, body) = apiCall("$AUDIOCHAN_API/audios/slug/$slug", "GET", null, apiHeaders, userAgent)
        if (status == 404 || status == 405) {
            val fallback = apiCall("$AUDIOCHAN_API/audios/slug/$slug", "POST", "", apiHeaders, userAgent)
            status = fallback.first
            body = fallback.second
        }
        if (status != 200) {
            throw EchoError.Custom("resolve_failed", "audiochan lookup returned HTTP $status").asException()
        }

        val slugObj = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
        parseAudiochanFileUrl(slugObj)?.let { fileUrl ->
            return ResolvedAudio(
                url = fileUrl,
                headers = browserHeaders(pageUrl),
                extension = extensionFromUrl(fileUrl, "m4a"),
            )
        }

        val audioId = parseJsonField(slugObj, "id")
            ?: throw EchoError.Custom("resolve_failed", "audiochan audio id not found").asException()
        val fileId = parseAudiochanFileId(slugObj)

        val verificationMessage = if (clearanceCookie.isNotBlank()) {
            "audiochan verification expired — pass the check again in Settings"
        } else {
            AUDIOCHAN_VERIFICATION_MESSAGE
        }

        val intentBody = fileId?.let { "{\"file_id\":\"$it\"}" } ?: ""
        val intentResult = apiCall(
            "$AUDIOCHAN_API/audios/$audioId/play-intent",
            "POST",
            intentBody,
            apiHeaders,
            userAgent,
        )
        val playIntent = when (intentResult.first) {
            200 -> parseJsonField(intentResult.second, "play_intent")
            403 -> throw EchoError.Custom("audiochan_verification_required", verificationMessage).asException()
            404 -> null
            else -> throw EchoError.Custom(
                "resolve_failed",
                "audiochan play intent returned HTTP ${intentResult.first}",
            ).asException()
        }

        val streamPayload = buildString {
            append("{")
            var first = true
            if (playIntent != null) {
                append("\"play_intent\":\"$playIntent\"")
                first = false
            }
            if (fileId != null) {
                if (!first) append(",")
                append("\"file_id\":\"$fileId\"")
            }
            append("}")
        }
        val streamResult = apiCall(
            "$AUDIOCHAN_API/audios/$audioId/stream-url",
            "POST",
            streamPayload,
            apiHeaders,
            userAgent,
        )
        if (streamResult.first == 403) {
            throw EchoError.Custom("audiochan_verification_required", verificationMessage).asException()
        }
        if (streamResult.first != 200) {
            throw EchoError.Custom(
                "resolve_failed",
                "audiochan stream url returned HTTP ${streamResult.first}",
            ).asException()
        }
        val streamUrl = parseJsonField(streamResult.second, "url")
            ?: throw EchoError.Custom("resolve_failed", "audiochan stream url not found").asException()

        val mediaHeaders = mutableMapOf(
            "User-Agent" to userAgent,
            "Origin" to AUDIOCHAN_ORIGIN,
            "Referer" to AUDIOCHAN_REFERER,
        )
        if (clearanceCookie.isNotBlank()) {
            mediaHeaders["Cookie"] = clearanceCookie
        }

        return ResolvedAudio(
            url = streamUrl,
            headers = mediaHeaders,
            extension = extensionFromUrl(streamUrl, "m4a"),
        )
    }

    private suspend fun fetchHtml(url: String): String {
        val response = http.get(url) {
            header("User-Agent", BROWSER_USER_AGENT)
            header("Accept", "text/html,application/xhtml+xml,*/*")
        }
        val body = response.bodyAsText()
        if (response.status.value !in 200..299) {
            throw EchoError.Custom("resolve_failed", "HTTP ${response.status.value} from $url").asException()
        }
        return body
    }

    private suspend fun apiCall(
        url: String,
        method: String,
        body: String?,
        headers: Map<String, String>,
        userAgent: String = BROWSER_USER_AGENT,
    ): Pair<Int, String> {
        val response = if (method == "POST") {
            http.post(url) {
                header("User-Agent", userAgent)
                headers.forEach { (name, value) -> header(name, value) }
                if (body != null) {
                    setBody(body)
                    contentType(ContentType.Application.Json)
                }
            }
        } else {
            http.get(url) {
                header("User-Agent", userAgent)
                headers.forEach { (name, value) -> header(name, value) }
            }
        }
        return response.status.value to response.bodyAsText()
    }

    private fun browserHeaders(referer: String): Map<String, String> = mapOf(
        "User-Agent" to BROWSER_USER_AGENT,
        "Referer" to referer,
        "Accept" to "*/*",
    )

    companion object {
        private const val MAX_CACHE_ENTRIES = 64
        const val AUDIOCHAN_ORIGIN = "https://audiochan.com"
        const val AUDIOCHAN_REFERER = "https://audiochan.com/"
        const val AUDIOCHAN_API = "https://api.audiochan.com"
        const val AUDIOCHAN_STREAM = "https://stream.audiochan.com"
        const val AUDIOCHAN_VERIFICATION_MESSAGE =
            "audiochan needs browser verification — pass the check in Settings"

        const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private val soundgasmPattern = Regex(
            """(?:m4a|mp3|ogg)\s*:\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        )
        private val soundgasmDirect = Regex(
            """https?://(?:media\.)?soundgasm\.net/sounds/[^"'\s<>]+""",
            RegexOption.IGNORE_CASE,
        )
        private val whypMp3 = Regex(
            """https://cdn\.whyp\.it/[0-9a-fA-F\-]+\.mp3(?:\?[^"'\s,<>]*)?""",
        )
        private val whypFlac = Regex(
            """https://cdn\.whyp\.it/[0-9a-fA-F\-]+\.flac(?:\?[^"'\s,<>]*)?""",
        )
        private val audiochanSlug = Regex(
            """(?i)audiochan\.com/(?:embed/)?(?:a|s)/([a-zA-Z0-9_-]+)""",
        )
        private val audiochanUaRegex = Regex(""""userAgent"\s*:\s*"([^"]+)"""")

        fun parseSoundgasm(html: String): String? =
            soundgasmPattern.find(html)?.groupValues?.getOrNull(1)
                ?: soundgasmDirect.find(html)?.value

        fun parseWhyp(html: String): String? {
            if (!html.contains("cdn.whyp.it", ignoreCase = true)) return null
            val target = if ('\\' in html) {
                html
                    .replace("\\u002F", "/")
                    .replace("\\u002f", "/")
                    .replace("\\u0026", "&")
                    .replace("\\/", "/")
            } else {
                html
            }
            return whypMp3.find(target)?.value ?: whypFlac.find(target)?.value
        }

        fun parseAudiochanSlug(text: String): String? =
            audiochanSlug.find(text)?.groupValues?.getOrNull(1)

        /** Reads `audioFile.id` from the audiochan slug response when present. */
        fun parseAudiochanFileId(json: String): String? {
            val rootObj = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull() ?: return null
            return parseAudiochanFileId(rootObj)
        }

        private fun parseAudiochanFileId(rootObj: JsonObject?): String? {
            if (rootObj == null) return null
            fun from(obj: JsonObject?): String? {
                val file = obj?.get("audioFile")?.let { runCatching { it.jsonObject }.getOrNull() }
                    ?: obj?.get("audio_file")?.let { runCatching { it.jsonObject }.getOrNull() }
                    ?: return null
                val id = file["id"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                return id?.takeIf { it.isNotBlank() && it != "null" }
            }
            return from(rootObj) ?: runCatching { from(rootObj["data"]?.jsonObject) }.getOrNull()
        }

        /** Reads `audioFile.url` from the audiochan slug response when present. */
        fun parseAudiochanFileUrl(json: String): String? {
            val rootObj = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull() ?: return null
            return parseAudiochanFileUrl(rootObj)
        }

        private fun parseAudiochanFileUrl(rootObj: JsonObject?): String? {
            if (rootObj == null) return null
            fun from(obj: JsonObject?): String? {
                val file = obj?.get("audioFile")?.let { runCatching { it.jsonObject }.getOrNull() }
                    ?: obj?.get("audio_file")?.let { runCatching { it.jsonObject }.getOrNull() }
                    ?: return null
                val url = file["url"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                return url?.takeIf { it.isNotBlank() && it != "null" }
            }
            return from(rootObj) ?: runCatching { from(rootObj["data"]?.jsonObject) }.getOrNull()
        }

        fun parseJsonField(json: String, field: String): String? {
            val rootObj = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull() ?: return null
            return parseJsonField(rootObj, field)
        }

        private fun parseJsonField(rootObj: JsonObject?, field: String): String? {
            if (rootObj == null) return null
            fun value(obj: JsonObject): String? {
                val prim = obj[field]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                return prim?.takeIf { it.isNotBlank() && it != "null" }
            }
            return value(rootObj) ?: runCatching { rootObj["data"]?.jsonObject?.let(::value) }.getOrNull()
        }

        fun extensionFromUrl(url: String, fallback: String): String {
            val path = url.substringBefore('?').substringBefore('#').lowercase()
            val candidate = path.substringAfterLast('.', "")
            return if (candidate in setOf("mp3", "m4a", "flac", "ogg", "opus", "wav", "aac")) {
                candidate
            } else {
                fallback
            }
        }

        fun mimeTypeForExtension(extension: String): String? = when (extension.lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "flac" -> "audio/flac"
            "ogg" -> "audio/ogg"
            "opus" -> "audio/opus"
            "wav" -> "audio/wav"
            else -> null
        }

        fun extractCookieValue(cookieHeader: String?, name: String): String? {
            if (cookieHeader.isNullOrBlank()) return null
            return cookieHeader
                .split(';')
                .map { it.trim() }
                .firstOrNull { it.startsWith("$name=") }
                ?.substringAfter('=')
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }

        @OptIn(ExperimentalEncodingApi::class)
        fun extractAudiochanUserAgent(cookie: String?): String? {
            val rawValue = extractCookieValue(cookie, "__Secure-ac.session_data") ?: return null
            val token = rawValue.substringBefore('.').trim()
            if (token.isEmpty()) return null
            val pad = (4 - (token.length % 4)) % 4
            val padded = if (pad == 0) token else token + "=".repeat(pad)
            val decoded = runCatching {
                Base64.Default.decode(padded).decodeToString()
            }.getOrNull() ?: return null
            return audiochanUaRegex.find(decoded)?.groupValues?.getOrNull(1)
        }
    }
}
