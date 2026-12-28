package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.models.Artist
import dev.brahmkshatriya.echo.models.ItemAction
import dev.brahmkshatriya.echo.models.PartialDate
import dev.brahmkshatriya.echo.models.Playability
import dev.brahmkshatriya.echo.models.Streamable
import dev.brahmkshatriya.echo.models.Track
import dev.brahmkshatriya.echo.models.artist
import dev.brahmkshatriya.echo.models.track
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

internal val SUPPORTED_HOSTS = listOf("soundgasm", "whyp", "audiochan")

internal val HOST_DISPLAY_NAMES = mapOf(
    "soundgasm" to "Soundgasm",
    "whyp" to "Whyp",
    "audiochan" to "Audiochan",
)

@Serializable
internal data class DawngasmAudioLink(
    val host: String,
    val url: String,
)

@Serializable
internal data class DawngasmPostSummary(
    val id: String,
    val title: String,
    val subreddit: String = "",
    val author: String = "",
    val score: Long = 0L,
    val created: String? = null,
    val audio: List<DawngasmAudioLink> = emptyList(),
    val deleted: Int = 0,
)

@Serializable
internal data class DawngasmSearchResponse(
    val rows: List<DawngasmPostSummary>,
    val hasMore: Boolean = false,
    val nextCursor: String? = null,
    val page: Int = 1,
    val engine: String = "sqlite",
    val tagFacets: Map<String, Int> = emptyMap(),
)

@Serializable
internal data class DawngasmPostTags(
    val title: List<String> = emptyList(),
    val flair: List<String> = emptyList(),
)

@Serializable
internal data class DawngasmPostDetail(
    val id: String,
    val title: String,
    val subreddit: String = "",
    val author: String = "",
    val flair: String? = null,
    val score: Long = 0L,
    val created: String? = null,
    @SerialName("created_unix")
    val createdUnix: Long? = null,
    val summary: String? = null,
    val selftext: String? = null,
    @SerialName("body_state")
    val bodyState: Int? = null,
    val url: String? = null,
    val deleted: Int = 0,
    val tags: DawngasmPostTags = DawngasmPostTags(),
    val audio: List<DawngasmAudioLink> = emptyList(),
)

@Serializable
internal data class DawngasmSuggestion(
    val id: String,
    val title: String,
    val subreddit: String = "",
    val deleted: Int = 0,
)

@Serializable
internal data class DawngasmSuggestResponse(
    val suggestions: List<DawngasmSuggestion> = emptyList(),
)

@Serializable
internal data class DawngasmTagEntry(
    val tag: String,
    val count: Long = 0L,
)

@Serializable
internal data class DawngasmTagsResponse(
    val tags: List<DawngasmTagEntry> = emptyList(),
)

@Serializable
internal data class DawngasmAuthorEntry(
    val author: String,
    val count: Long = 0L,
)

@Serializable
internal data class DawngasmAuthorsResponse(
    val authors: List<DawngasmAuthorEntry> = emptyList(),
)

@Serializable
internal data class DawngasmSubredditEntry(
    val subreddit: String,
    val count: Long = 0L,
)

@Serializable
internal data class DawngasmSubredditsResponse(
    val subreddits: List<DawngasmSubredditEntry> = emptyList(),
)

@Serializable
internal data class DawngasmSimilarPost(
    val id: String,
    val title: String,
    val subreddit: String = "",
    val author: String = "",
    val score: Long = 0L,
    val created: String? = null,
    val deleted: Int = 0,
    val distance: Double? = null,
)

@Serializable
internal data class DawngasmSimilarResponse(
    val posts: List<DawngasmSimilarPost> = emptyList(),
)

internal fun parseSearchResponse(root: JsonObject): DawngasmSearchResponse {
    val columns = root["columns"]?.jsonArray?.mapNotNull { it.jsonPrimitiveOrNull()?.contentOrNull }.orEmpty()
    val rawRows = root["rows"]?.jsonArray.orEmpty()
    val colIndex = columns.withIndex().associate { (index, name) -> name to index }

    val idIdx = colIndex["id"]
    val titleIdx = colIndex["title"]
    val subIdx = colIndex["subreddit"]
    val authorIdx = colIndex["author"]
    val scoreIdx = colIndex["score"]
    val createdIdx = colIndex["created"]
    val audioIdx = colIndex["audio"]
    val deletedIdx = colIndex["deleted"]

    val rows = rawRows.mapNotNull { element ->
        val row = (element as? JsonArray) ?: return@mapNotNull null
        val id = idIdx?.let { row.stringAt(it) }?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val title = titleIdx?.let { row.stringAt(it) } ?: id
        val subreddit = subIdx?.let { row.stringAt(it) }.orEmpty()
        val author = authorIdx?.let { row.stringAt(it) }.orEmpty()
        val score = scoreIdx?.let { row.longAt(it) } ?: 0L
        val created = createdIdx?.let { row.stringAt(it) }
        val deleted = deletedIdx?.let { row.intAt(it) } ?: 0
        val audio = audioIdx?.let { idx ->
            (row.getOrNull(idx) as? JsonArray)?.mapNotNull { audioEl ->
                val obj = audioEl as? JsonObject ?: return@mapNotNull null
                val host = obj["host"]?.jsonPrimitiveOrNull()?.contentOrNull?.lowercase() ?: return@mapNotNull null
                val url = obj["url"]?.jsonPrimitiveOrNull()?.contentOrNull ?: return@mapNotNull null
                DawngasmAudioLink(host = host, url = url)
            }
        }.orEmpty()

        DawngasmPostSummary(
            id = id,
            title = title,
            subreddit = subreddit,
            author = author,
            score = score,
            created = created,
            audio = audio,
            deleted = deleted,
        )
    }

    val hasMore = root["hasMore"]?.jsonPrimitiveOrNull()?.contentOrNull?.toBooleanStrictOrNull() ?: false
    val nextCursor = root["nextCursor"]?.jsonPrimitiveOrNull()?.contentOrNull?.takeIf { it.isNotBlank() }
    val page = root["page"]?.jsonPrimitiveOrNull()?.intOrNull ?: 1
    val engine = root["engine"]?.jsonPrimitiveOrNull()?.contentOrNull ?: "sqlite"
    val tagFacets = (root["facets"] as? JsonObject)
        ?.get("tags")
        ?.let { it as? JsonObject }
        ?.entries
        ?.mapNotNull { (tag, countEl) ->
            val count = countEl.jsonPrimitiveOrNull()?.intOrNull ?: return@mapNotNull null
            tag to count
        }
        ?.toMap()
        .orEmpty()

    return DawngasmSearchResponse(
        rows = rows,
        hasMore = hasMore,
        nextCursor = nextCursor,
        page = page,
        engine = engine,
        tagFacets = tagFacets,
    )
}

private fun JsonElement.jsonPrimitiveOrNull(): JsonPrimitive? = this as? JsonPrimitive

private fun JsonArray.stringAt(index: Int): String? =
    getOrNull(index)?.jsonPrimitiveOrNull()?.takeUnless { it.isString.not() && it.content == "null" }?.contentOrNull

private fun JsonArray.longAt(index: Int): Long? =
    getOrNull(index)?.jsonPrimitiveOrNull()?.longOrNull

private fun JsonArray.intAt(index: Int): Int? =
    getOrNull(index)?.jsonPrimitiveOrNull()?.intOrNull

internal fun parsePartialDate(created: String?): PartialDate? {
    if (created.isNullOrBlank()) return null
    val datePart = created.substringBefore(' ').trim()
    val parts = datePart.split('-')
    if (parts.size < 3) return null
    val year = parts[0].toIntOrNull() ?: return null
    val month = parts[1].toIntOrNull()?.takeIf { it in 1..12 }
    val day = parts[2].toIntOrNull()?.takeIf { month != null && it in 1..31 }
    return runCatching { PartialDate(year = year, month = month, day = day) }.getOrNull()
}

internal fun supportedAudioLinks(
    audio: List<DawngasmAudioLink>,
    enabledHosts: Set<String> = SUPPORTED_HOSTS.toSet(),
): List<DawngasmAudioLink> {
    val active = if (enabledHosts.isEmpty()) SUPPORTED_HOSTS.toSet() else enabledHosts
    return audio.filter { link ->
        val host = link.host.lowercase()
        host in active && host in HOST_DISPLAY_NAMES
    }
}

internal fun formatSubtitle(subreddit: String, score: Long, hosts: List<String>): String {
    val parts = mutableListOf<String>()
    if (subreddit.isNotBlank()) parts += "r/$subreddit"
    if (score > 0) parts += "▲ $score"
    if (hosts.isNotEmpty()) parts += hosts.distinct().joinToString(" · ")
    return parts.joinToString(" • ")
}

internal fun authorToArtist(author: String, count: Long? = null): Artist =
    artist(id = author, name = author) {
        subtitle = buildString {
            append("u/")
            append(author)
            if (count != null && count > 0) {
                append(" • ")
                append(count)
                append(" posts")
            }
        }
        actions(ItemAction.Share)
    }

internal fun DawngasmPostSummary.toTrack(enabledHosts: Set<String>): Track {
    val supported = supportedAudioLinks(audio, enabledHosts)
    return track(id = id, title = title) {
        type = Track.Type.Podcast
        isExplicit = true
        if (author.isNotBlank()) {
            artists = listOf(authorToArtist(author))
        }
        subtitle = formatSubtitle(subreddit, score, supported.map { it.host })
        releaseDate = parsePartialDate(created)
        extra("subreddit", subreddit)
        extra("score", score.toString())
        if (supported.isNotEmpty()) {
            extra("primary_host", supported.first().host)
            extra("primary_url", supported.first().url)
        }
        actions(ItemAction.Radio, ItemAction.Share)
    }
}

internal fun DawngasmSimilarPost.toTrack(): Track =
    track(id = id, title = title) {
        type = Track.Type.Podcast
        isExplicit = true
        if (author.isNotBlank()) {
            artists = listOf(authorToArtist(author))
        }
        subtitle = formatSubtitle(subreddit, score, emptyList())
        releaseDate = parsePartialDate(created)
        extra("subreddit", subreddit)
        extra("score", score.toString())
        actions(ItemAction.Radio, ItemAction.Share)
    }

internal fun DawngasmSuggestion.toTrack(): Track =
    track(id = id, title = title) {
        type = Track.Type.Podcast
        isExplicit = true
        if (subreddit.isNotBlank()) {
            subtitle = "r/$subreddit"
            extra("subreddit", subreddit)
        }
        actions(ItemAction.Radio, ItemAction.Share)
    }

internal fun DawngasmPostDetail.toTrack(enabledHosts: Set<String>): Track {
    val supported = supportedAudioLinks(audio, enabledHosts)
    val allTags = (tags.flair + tags.title).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    val streamablesList = supported.mapIndexed { index, link ->
        val hostLabel = HOST_DISPLAY_NAMES[link.host.lowercase()] ?: link.host
        Streamable(
            id = "${link.host}-$index",
            kind = Streamable.Kind.Audio,
            quality = when (link.host.lowercase()) {
                "soundgasm" -> 3
                "whyp" -> 2
                "audiochan" -> 1
                else -> 0
            },
            label = if (supported.count { it.host == link.host } > 1) {
                "$hostLabel #${index + 1}"
            } else {
                hostLabel
            },
            extras = mapOf(
                "host" to link.host.lowercase(),
                "url" to link.url,
            ),
        )
    }

    val descParts = mutableListOf<String>()
    val metaLine = buildList {
        if (subreddit.isNotBlank()) add("r/$subreddit")
        if (author.isNotBlank()) add("u/$author")
        if (!flair.isNullOrBlank()) add(flair)
        if (score > 0) add("▲ $score")
    }.joinToString(" • ")
    if (metaLine.isNotEmpty()) descParts += metaLine
    if (!summary.isNullOrBlank()) descParts += summary.trim()
    if (!selftext.isNullOrBlank()) descParts += selftext.trim()

    return track(id = id, title = title) {
        type = Track.Type.Podcast
        isExplicit = true
        if (author.isNotBlank()) {
            artists = listOf(authorToArtist(author))
        }
        subtitle = formatSubtitle(subreddit, score, supported.map { it.host })
        description = descParts.joinToString("\n\n").ifBlank { null }
        genres = allTags.take(20)
        releaseDate = parsePartialDate(created)
        extra("subreddit", subreddit)
        extra("score", score.toString())
        extra("reddit_url", "https://www.reddit.com/comments/$id")
        if (streamablesList.isNotEmpty()) {
            streamables(streamablesList)
        } else {
            val hostNames = audio.map { it.host }.distinct()
            val reason = if (hostNames.isNotEmpty()) {
                "Only unsupported/disabled hosts available: ${hostNames.joinToString(", ")}"
            } else {
                "No supported audio links found on this post"
            }
            playability = Playability.Unavailable(reason)
        }
        actions(ItemAction.Radio, ItemAction.Share)
    }
}

private val REDDIT_COMMENT_ID_REGEX = Regex(
    """(?:reddit\.com/(?:r/[^/]+/)?comments/)([a-z0-9]+)""",
    RegexOption.IGNORE_CASE,
)

internal fun extractRedditPostId(url: String): String? =
    REDDIT_COMMENT_ID_REGEX.find(url)?.groupValues?.getOrNull(1)?.lowercase()

internal data class ParsedSearchQuery(
    val text: String? = null,
    val tags: List<String> = emptyList(),
    val excludeTags: List<String> = emptyList(),
    val hosts: Set<String> = emptySet(),
    val excludeHosts: Set<String> = emptySet(),
    val author: String? = null,
    val subreddit: String? = null,
    val sort: String? = null,
    val window: String? = null,
    val kind: String? = null,
    val showDeleted: String? = null,
)

private val BRACKET_TAG_REGEX = Regex("""(-?)\[([^\[\]]+)\]""")
private val QUOTED_DIRECTIVE_REGEX = Regex("""(-?)(tag|tags|t):"([^"]+)"""", RegexOption.IGNORE_CASE)
private val WINDOW_VALUE_REGEX = Regex("""^(?:all|month|6m|year|\d+d)$""", RegexOption.IGNORE_CASE)

/**
 * Parses power-user search directives mixed with plain text:
 * - `[f4m]` / `#f4m` / `tag:f4m` / `tag:"script fill"` -> include tag
 * - `-[m4f]` / `-#m4f` / `-tag:m4f` -> exclude tag
 * - `r/gonewildaudio` / `sub:gonewildaudio` / `subreddit:gonewildaudio` -> subreddit
 * - `u/author` / `author:author` -> author
 * - `host:soundgasm` / `-host:audiochan` -> include/exclude audio host
 * - `sort:top|new|relevance` -> sort order
 * - `window:all|month|6m|year|Nd` -> time window
 * - `kind:title|flair` -> tag kind filter
 * - `deleted:0|1|only` -> deleted post visibility
 */
internal fun parseSearchQuery(raw: String): ParsedSearchQuery {
    val tags = mutableListOf<String>()
    val excludeTags = mutableListOf<String>()
    val hosts = mutableSetOf<String>()
    val excludeHosts = mutableSetOf<String>()
    var author: String? = null
    var subreddit: String? = null
    var sort: String? = null
    var window: String? = null
    var kind: String? = null
    var showDeleted: String? = null

    fun normalizeTag(value: String): String =
        value.trim().lowercase().replace(Regex("""\s+"""), " ")

    var remaining = raw

    // 1. Extract bracket tags like [f4m] or -[script fill]
    remaining = BRACKET_TAG_REGEX.replace(remaining) { match ->
        val negated = match.groupValues[1] == "-"
        val tag = normalizeTag(match.groupValues[2])
        if (tag.isNotEmpty()) {
            if (negated) excludeTags += tag else tags += tag
        }
        " "
    }

    // 2. Extract quoted tag directives like tag:"script fill" or -tag:"script offer"
    remaining = QUOTED_DIRECTIVE_REGEX.replace(remaining) { match ->
        val negated = match.groupValues[1] == "-"
        val tag = normalizeTag(match.groupValues[3])
        if (tag.isNotEmpty()) {
            if (negated) excludeTags += tag else tags += tag
        }
        " "
    }

    // 3. Parse remaining whitespace-separated tokens
    val textTokens = mutableListOf<String>()
    for (token in remaining.trim().split(Regex("""\s+"""))) {
        if (token.isEmpty()) continue
        val negated = token.startsWith("-") && token.length > 1
        val body = if (negated) token.substring(1) else token
        val lower = body.lowercase()

        when {
            lower.startsWith("tag:") || lower.startsWith("tags:") || lower.startsWith("t:") -> {
                val value = normalizeTag(body.substringAfter(':'))
                if (value.isNotEmpty()) {
                    value.split(',').map(::normalizeTag).filter { it.isNotEmpty() }.forEach {
                        if (negated) excludeTags += it else tags += it
                    }
                } else {
                    textTokens += token
                }
            }

            body.startsWith("#") && body.length > 1 -> {
                val value = normalizeTag(body.substring(1).replace('_', ' '))
                if (value.isNotEmpty()) {
                    if (negated) excludeTags += value else tags += value
                }
            }

            lower.startsWith("r/") && body.length > 2 -> {
                subreddit = body.substring(2).trim().ifEmpty { subreddit }
            }

            lower.startsWith("sub:") || lower.startsWith("subreddit:") -> {
                val value = body.substringAfter(':').trim()
                if (value.isNotEmpty()) subreddit = value
            }

            lower.startsWith("u/") && body.length > 2 -> {
                author = body.substring(2).trim().ifEmpty { author }
            }

            lower.startsWith("author:") -> {
                val value = body.substringAfter(':').removePrefix("u/").removePrefix("U/").trim()
                if (value.isNotEmpty()) author = value
            }

            lower.startsWith("host:") || lower.startsWith("hosts:") -> {
                val values = body.substringAfter(':')
                    .lowercase()
                    .split(',')
                    .map { it.trim() }
                    .filter { it in HOST_DISPLAY_NAMES }
                if (values.isNotEmpty()) {
                    if (negated) excludeHosts += values else hosts += values
                } else {
                    textTokens += token
                }
            }

            lower.startsWith("sort:") -> {
                val value = body.substringAfter(':').lowercase().trim()
                if (value in setOf("top", "new", "relevance")) {
                    sort = value
                } else {
                    textTokens += token
                }
            }

            lower.startsWith("window:") || lower.startsWith("time:") -> {
                val value = body.substringAfter(':').lowercase().trim()
                if (WINDOW_VALUE_REGEX.matches(value)) {
                    window = value
                } else {
                    textTokens += token
                }
            }

            lower.startsWith("kind:") -> {
                val value = body.substringAfter(':').lowercase().trim()
                if (value in setOf("title", "flair")) {
                    kind = value
                } else {
                    textTokens += token
                }
            }

            lower.startsWith("deleted:") -> {
                val value = body.substringAfter(':').lowercase().trim()
                if (value in setOf("0", "1", "only")) {
                    showDeleted = value
                } else {
                    textTokens += token
                }
            }

            else -> textTokens += token
        }
    }

    val text = textTokens.joinToString(" ").trim().ifEmpty { null }
    return ParsedSearchQuery(
        text = text,
        tags = tags.distinct(),
        excludeTags = excludeTags.distinct(),
        hosts = hosts,
        excludeHosts = excludeHosts,
        author = author,
        subreddit = subreddit,
        sort = sort,
        window = window,
        kind = kind,
        showDeleted = showDeleted,
    )
}

