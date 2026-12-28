package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.Extension
import dev.brahmkshatriya.echo.dsl.EchoStorage
import dev.brahmkshatriya.echo.dsl.extension
import dev.brahmkshatriya.echo.models.Artist
import dev.brahmkshatriya.echo.models.ChoiceOption
import dev.brahmkshatriya.echo.models.DeepLinkTarget
import dev.brahmkshatriya.echo.models.EchoError
import dev.brahmkshatriya.echo.models.FeedButtons
import dev.brahmkshatriya.echo.models.FeedFilter
import dev.brahmkshatriya.echo.models.FeedFilterGroup
import dev.brahmkshatriya.echo.models.FeedFilterOption
import dev.brahmkshatriya.echo.models.FeedQuery
import dev.brahmkshatriya.echo.models.FeedRef
import dev.brahmkshatriya.echo.models.FeedSearch
import dev.brahmkshatriya.echo.models.FeedSort
import dev.brahmkshatriya.echo.models.FeedSortOption
import dev.brahmkshatriya.echo.models.QuickSearchItem
import dev.brahmkshatriya.echo.models.StandardFeedItem
import dev.brahmkshatriya.echo.models.Track
import dev.brahmkshatriya.echo.models.WebProfile
import dev.brahmkshatriya.echo.models.WebViewTask
import dev.brahmkshatriya.echo.models.asException
import dev.brahmkshatriya.echo.models.radio
import dev.brahmkshatriya.echo.models.toFeedPage
import dev.brahmkshatriya.echo.models.toStreamMedia
import dev.brahmkshatriya.echo.models.track
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val AUDIOCHAN_CLEARANCE_PATH = "audiochan_clearance.json"

private val SORT_OPTIONS = listOf(
    FeedSortOption("relevance", "Relevance"),
    FeedSortOption("top", "Top"),
    FeedSortOption("new", "Newest"),
)

private val WINDOW_OPTIONS = listOf(
    "all" to "All Time",
    "7d" to "Week",
    "month" to "Month",
    "6m" to "6 Months",
    "year" to "Year",
)

private val KIND_OPTIONS = listOf(
    "any" to "Title & Flair",
    "title" to "Title Only",
    "flair" to "Flair Only",
)

private val ENGINE_OPTIONS = listOf(
    "exact" to "Exact (SQLite)",
    "quick" to "Quick (Typo-tolerant)",
)

private val AUDIENCE_TAG_KEYS = AUDIENCE_TAGS.map { it.first }.toSet()

private data class EffectiveSearchQuery(
    val text: String?,
    val audience: String?,
    val tags: List<String>,
    val excludeTags: List<String>,
    val hosts: Set<String>,
    val excludeHosts: Set<String>,
    val author: String?,
    val subreddit: String?,
    val kind: String?,
    val sort: String,
    val window: String,
    val showDeleted: String,
    val useQuick: Boolean,
)

private data class SearchExecutionResult(
    val query: EffectiveSearchQuery,
    val response: DawngasmSearchResponse,
    val nextCursor: String?,
    val buttons: FeedButtons,
)

@Extension("dawngasm")
val dawngasm = extension {
    val cleanTitles by settings.switch(
        key = "clean_titles",
        title = "Clean Titles",
        default = true,
        summary = "Strip [tag] brackets from titles so they fit cleanly in cards and the mini-player.",
    )
    val enabledHostsSetting by settings.multiChoice(
        key = "enabled_hosts",
        title = "Audio Hosts",
        options = listOf(
            ChoiceOption("soundgasm", "Soundgasm"),
            ChoiceOption("whyp", "Whyp"),
            ChoiceOption("audiochan", "Audiochan"),
        ),
        default = SUPPORTED_HOSTS.toSet(),
        summary = "Default hosts used for results and playback links.",
    )
    val defaultWindow by settings.choice(
        key = "default_window",
        title = "Default Top Window",
        options = listOf(
            ChoiceOption("all", "All Time"),
            ChoiceOption("year", "Past Year"),
            ChoiceOption("6m", "Past 6 Months"),
            ChoiceOption("month", "Past Month"),
            ChoiceOption("7d", "Past Week"),
        ),
        default = "all",
        summary = "Default time window applied to Top feeds.",
    )
    val pageSize by settings.slider(
        key = "page_size",
        title = "Page Size",
        range = 10..100,
        step = 10,
        default = 30,
        summary = "Number of posts fetched per page.",
    )
    val preferQuickSearch by settings.switch(
        key = "prefer_quick_search",
        title = "Typo-Tolerant Search",
        default = false,
        summary = "Use /quick (typo-tolerant) instead of exact SQLite /search by default.",
    )

    val json = Json { ignoreUnknownKeys = true }
    val api = DawngasmApi(http)
    val extractors = AudioExtractors(
        http = http,
        clearanceProvider = {
            val raw = storage.readText(EchoStorage.StorageArea.Persistent, AUDIOCHAN_CLEARANCE_PATH)
                ?: return@AudioExtractors AudiochanClearance()
            runCatching { json.decodeFromString<AudiochanClearance>(raw) }
                .getOrElse { AudiochanClearance() }
        },
    )

    var cachedTopTags: List<DawngasmTagEntry> = emptyList()
    var cachedSubreddits: List<DawngasmSubredditEntry> = emptyList()

    fun activeHosts(): Set<String> =
        enabledHostsSetting.value.filter { it in HOST_DISPLAY_NAMES }.toSet()
            .ifEmpty { SUPPORTED_HOSTS.toSet() }

    suspend fun getTopTags(): List<DawngasmTagEntry> {
        if (cachedTopTags.isEmpty()) {
            cachedTopTags = runCatching { api.tags(limit = 40) }.getOrDefault(emptyList())
        }
        return cachedTopTags
    }

    suspend fun getTopSubreddits(): List<DawngasmSubredditEntry> {
        if (cachedSubreddits.isEmpty()) {
            cachedSubreddits = runCatching { api.subreddits(limit = 15) }.getOrDefault(emptyList())
        }
        return cachedSubreddits
    }

    fun tagCategory(idPrefix: String, tag: DawngasmTagEntry): StandardFeedItem.Category =
        StandardFeedItem.Category(
            id = "$idPrefix:${tag.tag}",
            title = tag.tag,
            subtitle = "${formatCount(tag.count)} posts",
            backgroundColor = tagCategoryColor(tag.tag),
            feed = FeedRef(id = "tag:${tag.tag}", title = tag.tag),
        )

    fun subredditCategory(idPrefix: String, sub: DawngasmSubredditEntry): StandardFeedItem.Category =
        StandardFeedItem.Category(
            id = "$idPrefix:${sub.subreddit}",
            title = "r/${sub.subreddit}",
            subtitle = "${formatCount(sub.count)} posts",
            backgroundColor = subredditCategoryColor(sub.subreddit),
            feed = FeedRef(id = "subreddit:${sub.subreddit}", title = "r/${sub.subreddit}"),
        )

    fun audienceCategories(idPrefix: String): List<StandardFeedItem.Category> =
        AUDIENCE_TAGS.map { (tag, label) ->
            StandardFeedItem.Category(
                id = "$idPrefix:$tag",
                title = label,
                backgroundColor = audienceCategoryColor(tag),
                feed = FeedRef(id = "tag:$tag", title = label),
            )
        }

    fun buildButtons(
        targetRef: FeedRef,
        query: EffectiveSearchQuery,
        topTags: List<DawngasmTagEntry>,
        topSubreddits: List<DawngasmSubredditEntry>,
        placeholder: String = "Search text, [tag], -[exclude], r/sub",
    ): FeedButtons {
        val audienceOptions = AUDIENCE_TAGS.map { (id, label) ->
            FeedFilterOption(
                id = id,
                title = label,
                selected = query.audience == id,
            )
        }

        val windowOptions = WINDOW_OPTIONS.map { (id, label) ->
            FeedFilterOption(
                id = id,
                title = label,
                selected = query.window == id,
            )
        }.let { defaults ->
            if (defaults.none { it.selected } && query.window.isNotBlank()) {
                defaults + FeedFilterOption(id = query.window, title = query.window, selected = true)
            } else {
                defaults
            }
        }

        val hostOptions = SUPPORTED_HOSTS.map { host ->
            FeedFilterOption(
                id = host,
                title = HOST_DISPLAY_NAMES[host] ?: host,
                selected = host in query.hosts && host !in query.excludeHosts,
                excluded = host in query.excludeHosts,
            )
        }

        val nonAudienceTopTags = topTags.filter { it.tag.lowercase() !in AUDIENCE_TAG_KEYS }
        val topTagCounts = nonAudienceTopTags.associate { it.tag to it.count.toInt() }
        val tagOptionsMap = linkedMapOf<String, FeedFilterOption>()
        query.tags.filter { it !in AUDIENCE_TAG_KEYS }.forEach { tag ->
            tagOptionsMap[tag] = FeedFilterOption(
                id = tag,
                title = tag,
                selected = true,
                count = topTagCounts[tag],
            )
        }
        query.excludeTags.forEach { tag ->
            tagOptionsMap[tag] = FeedFilterOption(
                id = tag,
                title = tag,
                excluded = true,
                count = topTagCounts[tag],
            )
        }
        nonAudienceTopTags.take(24).forEach { entry ->
            tagOptionsMap.getOrPut(entry.tag) {
                FeedFilterOption(id = entry.tag, title = entry.tag, count = entry.count.toInt())
            }
        }

        val subredditOptionsMap = linkedMapOf<String, FeedFilterOption>()
        query.subreddit?.takeIf { it.isNotBlank() }?.let { activeSub ->
            subredditOptionsMap[activeSub.lowercase()] = FeedFilterOption(
                id = activeSub,
                title = "r/$activeSub",
                selected = true,
            )
        }
        topSubreddits.take(15).forEach { sub ->
            subredditOptionsMap.getOrPut(sub.subreddit.lowercase()) {
                FeedFilterOption(
                    id = sub.subreddit,
                    title = "r/${sub.subreddit}",
                    selected = query.subreddit.equals(sub.subreddit, ignoreCase = true),
                    count = sub.count.toInt(),
                )
            }
        }

        val activeKind = query.kind ?: "any"
        val activeEngine = if (query.useQuick) "quick" else "exact"

        val groups = buildList {
            add(
                FeedFilterGroup.Single(
                    id = "audience",
                    title = "Audience",
                    options = audienceOptions,
                    inline = true,
                ),
            )
            add(
                FeedFilterGroup.Single(
                    id = "window",
                    title = "Time Window",
                    options = windowOptions,
                    required = true,
                    inline = true,
                ),
            )
            add(
                FeedFilterGroup.Multi(
                    id = "tags",
                    title = "Tags",
                    options = tagOptionsMap.values.toList(),
                    supportsExclude = true,
                ),
            )
            add(
                FeedFilterGroup.Multi(
                    id = "hosts",
                    title = "Audio Hosts",
                    options = hostOptions,
                    supportsExclude = true,
                ),
            )
            if (subredditOptionsMap.isNotEmpty()) {
                add(
                    FeedFilterGroup.Single(
                        id = "subreddit",
                        title = "Subreddit",
                        options = subredditOptionsMap.values.toList(),
                    ),
                )
            }
            add(
                FeedFilterGroup.Single(
                    id = "kind",
                    title = "Tag Scope",
                    options = KIND_OPTIONS.map { (id, label) ->
                        FeedFilterOption(id = id, title = label, selected = activeKind == id)
                    },
                    required = true,
                ),
            )
            add(
                FeedFilterGroup.Single(
                    id = "engine",
                    title = "Search Engine",
                    options = ENGINE_OPTIONS.map { (id, label) ->
                        FeedFilterOption(id = id, title = label, selected = activeEngine == id)
                    },
                    required = true,
                ),
            )
            add(
                FeedFilterGroup.Toggle(
                    id = "show_deleted",
                    title = "Include Deleted Posts",
                    selected = query.showDeleted == "1",
                ),
            )
        }

        return FeedButtons(
            search = FeedSearch.Custom(placeholder = placeholder),
            sort = FeedSort.Custom(
                options = SORT_OPTIONS,
                selectedId = query.sort,
            ),
            filter = FeedFilter.Custom(groups = groups),
            customFeed = targetRef,
        )
    }

    suspend fun executeSearch(
        baseRef: FeedRef,
        rawText: String?,
        feedQuery: FeedQuery?,
        baseSort: String? = null,
        baseWindow: String? = null,
        baseTags: List<String> = emptyList(),
        baseSubreddit: String? = null,
        baseAuthor: String? = null,
        cursor: String? = null,
        placeholder: String = "Search text, [tag], -[exclude], r/sub",
    ): SearchExecutionResult {
        val searchInput = feedQuery?.search ?: rawText.orEmpty()
        val parsed = parseSearchQuery(searchInput)

        val defaultHosts = activeHosts()
        val filterHosts = feedQuery?.filters("hosts")
            ?.filter { it in HOST_DISPLAY_NAMES }
            ?.toSet()
            .orEmpty()
        val filterExcludedHosts = feedQuery?.excludedFilters("hosts")
            ?.filter { it in HOST_DISPLAY_NAMES }
            ?.toSet()
            .orEmpty()

        val hosts = when {
            filterHosts.isNotEmpty() -> filterHosts
            parsed.hosts.isNotEmpty() -> parsed.hosts
            else -> defaultHosts
        }
        val excludeHosts = (parsed.excludeHosts + filterExcludedHosts) - hosts

        val filterAudience = feedQuery?.filter("audience")?.lowercase()?.takeIf { it in AUDIENCE_TAG_KEYS }
        val combinedTags = (baseTags + parsed.tags + feedQuery?.filters("tags").orEmpty() + listOfNotNull(filterAudience))
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
        val activeAudience = filterAudience ?: combinedTags.firstOrNull { it in AUDIENCE_TAG_KEYS }
        val excludeTags = (parsed.excludeTags + feedQuery?.excludedFilters("tags").orEmpty())
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && it !in combinedTags }
            .distinct()

        val subreddit = feedQuery?.filter("subreddit")
            ?: parsed.subreddit
            ?: baseSubreddit

        val author = parsed.author ?: baseAuthor

        val kind = when (val k = feedQuery?.filter("kind") ?: parsed.kind) {
            "title", "flair" -> k
            else -> null
        }

        val window = parsed.window
            ?: feedQuery?.filter("window")?.takeIf { it.isNotBlank() }
            ?: baseWindow
            ?: "all"

        val showDeleted = when {
            parsed.showDeleted != null -> parsed.showDeleted
            feedQuery?.isToggled("show_deleted") == true -> "1"
            else -> "0"
        }

        val engineChoice = feedQuery?.filter("engine")
        val useQuick = when (engineChoice) {
            "quick" -> true
            "exact" -> false
            else -> preferQuickSearch.value
        }

        val rawSort = feedQuery?.sortId
            ?: parsed.sort
            ?: baseSort
            ?: if (!parsed.text.isNullOrBlank()) "relevance" else "top"
        val sort = if (rawSort == "relevance" && parsed.text.isNullOrBlank()) "top" else rawSort

        val effective = EffectiveSearchQuery(
            text = parsed.text,
            audience = activeAudience,
            tags = combinedTags,
            excludeTags = excludeTags,
            hosts = hosts,
            excludeHosts = excludeHosts,
            author = author,
            subreddit = subreddit,
            kind = kind,
            sort = sort,
            window = window,
            showDeleted = showDeleted,
            useQuick = useQuick,
        )

        val limit = pageSize.value
        val pageNum = if (effective.useQuick) cursor?.toIntOrNull()?.coerceAtLeast(1) ?: 1 else 1

        val response = if (effective.useQuick) {
            api.quickSearch(
                text = effective.text,
                tags = effective.tags,
                excludeTags = effective.excludeTags,
                hosts = effective.hosts,
                excludeHosts = effective.excludeHosts,
                author = effective.author,
                subreddit = effective.subreddit,
                kind = effective.kind,
                sort = effective.sort,
                window = effective.window,
                showDeleted = effective.showDeleted,
                facets = false,
                limit = limit,
                page = pageNum,
            )
        } else {
            api.search(
                text = effective.text,
                tags = effective.tags,
                excludeTags = effective.excludeTags,
                hosts = effective.hosts,
                excludeHosts = effective.excludeHosts,
                author = effective.author,
                subreddit = effective.subreddit,
                kind = effective.kind,
                sort = effective.sort,
                window = effective.window,
                showDeleted = effective.showDeleted,
                limit = limit,
                after = cursor,
            )
        }

        val nextCursor = if (!response.hasMore) {
            null
        } else if (response.engine == "meili") {
            (pageNum + 1).toString()
        } else {
            response.nextCursor
        }

        val topTags = getTopTags()
        val topSubs = getTopSubreddits()

        val buttons = buildButtons(
            targetRef = baseRef.copy(query = null),
            query = effective,
            topTags = topTags,
            topSubreddits = topSubs,
            placeholder = placeholder,
        )

        return SearchExecutionResult(
            query = effective,
            response = response,
            nextCursor = nextCursor,
            buttons = buttons,
        )
    }

    settings.category(
        key = "audiochan_section",
        title = "Audiochan",
        summary = "Browser verification for protected audiochan streams.",
    ) {
        action(
            key = "verify_audiochan",
            title = "Verify Audiochan",
            summary = "Open audiochan.com to pass browser verification and save cookies.",
        ) {
            val result = this@extension.webView.run(
                WebViewTask(
                    url = AudioExtractors.AUDIOCHAN_ORIGIN,
                    userAgent = AudioExtractors.BROWSER_USER_AGENT,
                    profile = WebProfile.Persistent("audiochan"),
                    interactive = true,
                    captureCookieUrls = listOf(
                        AudioExtractors.AUDIOCHAN_ORIGIN,
                        AudioExtractors.AUDIOCHAN_API,
                        AudioExtractors.AUDIOCHAN_STREAM,
                    ),
                    evaluateJsOnStop = "navigator.userAgent",
                ),
            )
            val cookieHeader = result.cookies.values
                .flatten()
                .distinctBy { it.name }
                .joinToString("; ") { "${it.name}=${it.value}" }
            val ua = result.jsResult?.trim('"').orEmpty()
                .ifBlank { AudioExtractors.extractAudiochanUserAgent(cookieHeader).orEmpty() }
                .ifBlank { AudioExtractors.BROWSER_USER_AGENT }

            if (cookieHeader.isBlank()) {
                this@extension.messages.show("No audiochan cookies captured")
                return@action
            }
            val saved = AudiochanClearance(cookie = cookieHeader, userAgent = ua)
            this@extension.storage.writeText(
                EchoStorage.StorageArea.Persistent,
                AUDIOCHAN_CLEARANCE_PATH,
                json.encodeToString(saved),
            )
            extractors.clearCache()
            this@extension.messages.show("Audiochan session saved")
        }

        action(
            key = "clear_audiochan_clearance",
            title = "Clear Audiochan Session",
            summary = "Remove saved audiochan verification cookies.",
        ) {
            this@extension.storage.delete(EchoStorage.StorageArea.Persistent, AUDIOCHAN_CLEARANCE_PATH)
            extractors.clearCache()
            this@extension.messages.show("Audiochan session cleared")
        }
    }

    settings.action(
        key = "clear_cache",
        title = "Clear Stream Cache",
        summary = "Remove cached resolved stream URLs.",
    ) {
        extractors.clearCache()
        cachedTopTags = emptyList()
        cachedSubreddits = emptyList()
        messages.show("Stream cache cleared")
    }

    onStart {
        log.info("Started ${info.name} v${info.version} (hosts=${activeHosts().joinToString(",")})")
    }

    home {
        feed {
            tabs(
                "discover" to "Discover",
                "top" to "Top",
                "new" to "New",
                "browse" to "Browse",
            )
            page { tab, cursor ->
                val hosts = activeHosts()
                val shouldClean = cleanTitles.value
                when (tab?.id) {
                    "top" -> {
                        val ref = FeedRef(
                            id = "search",
                            title = "Top Audios",
                            extras = mapOf("sort" to "top", "window" to defaultWindow.value),
                        )
                        val result = executeSearch(
                            baseRef = ref,
                            rawText = null,
                            feedQuery = null,
                            baseSort = "top",
                            baseWindow = defaultWindow.value,
                            cursor = cursor,
                        )
                        result.response.rows
                            .map { StandardFeedItem.Media(it.toTrack(result.query.hosts, shouldClean)) }
                            .toFeedPage(nextCursor = result.nextCursor, buttons = result.buttons)
                    }

                    "new" -> {
                        val ref = FeedRef(
                            id = "search",
                            title = "New Audios",
                            extras = mapOf("sort" to "new"),
                        )
                        val result = executeSearch(
                            baseRef = ref,
                            rawText = null,
                            feedQuery = null,
                            baseSort = "new",
                            cursor = cursor,
                        )
                        result.response.rows
                            .map { StandardFeedItem.Media(it.toTrack(result.query.hosts, shouldClean)) }
                            .toFeedPage(nextCursor = result.nextCursor, buttons = result.buttons)
                    }

                    "browse" -> {
                        val subs = api.subreddits(limit = 40)
                        val tags = api.tags(limit = 50)
                        cachedSubreddits = subs.take(15)
                        cachedTopTags = tags.take(40)
                        val items = buildList {
                            add(
                                StandardFeedItem.Categories(
                                    id = "browse-audiences",
                                    title = "Audience",
                                    layout = StandardFeedItem.Layout.Grid,
                                    categories = audienceCategories("browse-aud"),
                                ),
                            )
                            if (subs.isNotEmpty()) {
                                add(
                                    StandardFeedItem.Categories(
                                        id = "browse-subreddits",
                                        title = "Subreddits",
                                        layout = StandardFeedItem.Layout.Grid,
                                        categories = subs.map { subredditCategory("sub", it) },
                                    ),
                                )
                            }
                            if (tags.isNotEmpty()) {
                                val nonAudience = tags.filter { it.tag.lowercase() !in AUDIENCE_TAG_KEYS }
                                add(
                                    StandardFeedItem.Categories(
                                        id = "browse-tags",
                                        title = "Popular Tags",
                                        layout = StandardFeedItem.Layout.Grid,
                                        categories = nonAudience.map { tagCategory("tag", it) },
                                    ),
                                )
                            }
                        }
                        items.toFeedPage()
                    }

                    else -> {
                        val trending = api.search(
                            hosts = hosts,
                            sort = "top",
                            window = "month",
                            limit = 15,
                        )
                        val recent = api.search(
                            hosts = hosts,
                            sort = "new",
                            limit = 15,
                        )
                        val topTags = getTopTags().filter { it.tag.lowercase() !in AUDIENCE_TAG_KEYS }
                        val items = buildList {
                            add(
                                StandardFeedItem.Categories(
                                    id = "home-audiences",
                                    title = "Browse by Audience",
                                    layout = StandardFeedItem.Layout.Grid,
                                    categories = audienceCategories("home-aud"),
                                ),
                            )
                            if (trending.rows.isNotEmpty()) {
                                add(
                                    StandardFeedItem.TrackList(
                                        id = "trending-month",
                                        title = "Trending This Month",
                                        tracks = trending.rows.map { it.toTrack(hosts, shouldClean) },
                                        more = FeedRef(
                                            id = "search",
                                            title = "Trending This Month",
                                            extras = mapOf("sort" to "top", "window" to "month"),
                                        ),
                                    ),
                                )
                            }
                            if (recent.rows.isNotEmpty()) {
                                add(
                                    StandardFeedItem.TrackList(
                                        id = "recent",
                                        title = "Recently Posted",
                                        tracks = recent.rows.map { it.toTrack(hosts, shouldClean) },
                                        more = FeedRef(
                                            id = "search",
                                            title = "Recently Posted",
                                            extras = mapOf("sort" to "new"),
                                        ),
                                    ),
                                )
                            }
                            if (topTags.isNotEmpty()) {
                                add(
                                    StandardFeedItem.Categories(
                                        id = "popular-tags",
                                        title = "Popular Tags",
                                        layout = StandardFeedItem.Layout.Grid,
                                        categories = topTags.take(16).map { tagCategory("home-tag", it) },
                                    ),
                                )
                            }
                        }
                        items.toFeedPage()
                    }
                }
            }
        }
    }

    feeds {
        feed { ref ->
            val shouldClean = cleanTitles.value
            val isDynamicQuery = ref.id == "search" || ref.id.startsWith("author:")
            if (isDynamicQuery) {
                page { _, cursor ->
                    val baseSort = ref.extras["sort"]
                    val baseWindow = ref.extras["window"] ?: defaultWindow.value
                    val baseTags = ref.extras["tags"]
                        ?.split(',')
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() }
                        .orEmpty()
                    val baseSub = ref.extras["subreddit"]?.takeIf { it.isNotBlank() }
                    val baseAuthor = if (ref.id.startsWith("author:")) {
                        ref.id.removePrefix("author:")
                    } else {
                        ref.extras["author"]?.takeIf { it.isNotBlank() }
                    }
                    val result = executeSearch(
                        baseRef = ref,
                        rawText = ref.extras["rawQuery"],
                        feedQuery = ref.query,
                        baseSort = baseSort,
                        baseWindow = baseWindow,
                        baseTags = baseTags,
                        baseSubreddit = baseSub,
                        baseAuthor = baseAuthor,
                        cursor = cursor,
                    )
                    result.response.rows
                        .map { StandardFeedItem.Media(it.toTrack(result.query.hosts, shouldClean)) }
                        .toFeedPage(nextCursor = result.nextCursor, buttons = result.buttons)
                }
            } else {
                tabs(
                    "top" to "Top",
                    "new" to "New",
                    "month" to "This Month",
                    "year" to "This Year",
                )
                page { tab, cursor ->
                    val sort = if (tab?.id == "new") "new" else "top"
                    val window = when (tab?.id) {
                        "month" -> "month"
                        "year" -> "year"
                        else -> "all"
                    }
                    val result = when {
                        ref.id.startsWith("subreddit:") -> executeSearch(
                            baseRef = ref,
                            rawText = null,
                            feedQuery = ref.query,
                            baseSort = sort,
                            baseWindow = window,
                            baseSubreddit = ref.id.removePrefix("subreddit:"),
                            cursor = cursor,
                            placeholder = "Filter r/${ref.id.removePrefix("subreddit:")}...",
                        )

                        ref.id.startsWith("tag:") -> executeSearch(
                            baseRef = ref,
                            rawText = null,
                            feedQuery = ref.query,
                            baseSort = sort,
                            baseWindow = window,
                            baseTags = listOf(ref.id.removePrefix("tag:")),
                            cursor = cursor,
                            placeholder = "Filter [${ref.id.removePrefix("tag:")}]...",
                        )

                        else -> throw EchoError.Custom("not_found", "Unknown feed: ${ref.id}").asException()
                    }
                    result.response.rows
                        .map { StandardFeedItem.Media(it.toTrack(result.query.hosts, shouldClean)) }
                        .toFeedPage(nextCursor = result.nextCursor, buttons = result.buttons)
                }
            }
        }
    }

    search {
        suggestions {
            load { query ->
                val trimmed = query.trim()
                if (trimmed.isEmpty()) {
                    emptyList()
                } else {
                    val parsed = parseSearchQuery(trimmed)
                    val suggestQuery = parsed.text ?: trimmed
                    val items = api.suggest(suggestQuery)
                    val shouldClean = cleanTitles.value
                    buildList {
                        add(QuickSearchItem.Query(trimmed))
                        items.forEach { add(QuickSearchItem.Media(it.toTrack(shouldClean))) }
                    }
                }
            }
            delete { }
        }
        feed { query ->
            tabs(
                "all" to "All",
                "tracks" to "Audios",
                "artists" to "Authors",
                "tags" to "Tags",
            )
            page { tab, cursor ->
                val trimmed = query.trim()
                val parsed = parseSearchQuery(trimmed)
                val shouldClean = cleanTitles.value
                val searchRef = FeedRef(
                    id = "search",
                    title = if (trimmed.isNotEmpty()) "Search: $trimmed" else "Browse Audios",
                    extras = buildMap {
                        if (trimmed.isNotEmpty()) put("rawQuery", trimmed)
                    },
                )

                when (tab?.id) {
                    "artists" -> {
                        val prefix = parsed.author ?: parsed.text ?: trimmed
                        val hitRates = runCatching {
                            api.authorHitRates(limit = 500, minPosts = 20)
                        }.getOrDefault(emptyList())
                        val hitRateByAuthor = hitRates.associateBy { it.name.lowercase() }

                        if (prefix.isEmpty()) {
                            if (hitRates.isNotEmpty()) {
                                hitRates.take(50)
                                    .map { StandardFeedItem.Media(authorHitRateToArtist(it)) }
                                    .toFeedPage()
                            } else {
                                api.authors(prefix = null, limit = 40)
                                    .map { StandardFeedItem.Media(authorToArtist(it.author, it.count)) }
                                    .toFeedPage()
                            }
                        } else {
                            val apiMatches = api.authors(prefix = prefix, limit = 40)
                            val matchedItems = apiMatches.sortedWith(
                                compareByDescending<DawngasmAuthorEntry> {
                                    hitRateByAuthor[it.author.lowercase()]?.pctAboveP90 ?: -1.0
                                }.thenByDescending {
                                    hitRateByAuthor[it.author.lowercase()]?.pctAboveP99 ?: -1.0
                                }.thenByDescending { it.count },
                            ).map { entry ->
                                val hr = hitRateByAuthor[entry.author.lowercase()]
                                val artist = if (hr != null) authorHitRateToArtist(hr) else authorToArtist(entry.author, entry.count)
                                StandardFeedItem.Media(artist)
                            }
                            matchedItems.toFeedPage()
                        }
                    }

                    "tags" -> {
                        val prefix = parsed.text ?: trimmed
                        val tags = api.tags(prefix = prefix.ifEmpty { null }, limit = 60)
                        if (tags.isEmpty()) {
                            emptyList<StandardFeedItem>().toFeedPage()
                        } else {
                            listOf(
                                StandardFeedItem.Categories(
                                    id = "search-tags-grid",
                                    title = "Tags",
                                    layout = StandardFeedItem.Layout.Grid,
                                    categories = tags.map { tagCategory("search-tag", it) },
                                ),
                            ).toFeedPage()
                        }
                    }

                    "tracks" -> {
                        val result = executeSearch(
                            baseRef = searchRef,
                            rawText = trimmed,
                            feedQuery = null,
                            cursor = cursor,
                        )
                        result.response.rows
                            .map { StandardFeedItem.Media(it.toTrack(result.query.hosts, shouldClean)) }
                            .toFeedPage(nextCursor = result.nextCursor, buttons = result.buttons)
                    }

                    else -> {
                        val isFirstPage = cursor == null || cursor == "1"
                        val result = executeSearch(
                            baseRef = searchRef,
                            rawText = trimmed,
                            feedQuery = null,
                            baseWindow = if (trimmed.isEmpty()) defaultWindow.value else null,
                            cursor = cursor,
                        )
                        val items = buildList {
                            if (isFirstPage && trimmed.isNotEmpty()) {
                                val authorPrefix = parsed.author ?: parsed.text
                                if (!authorPrefix.isNullOrBlank()) {
                                    val matchingAuthors = runCatching {
                                        api.authors(prefix = authorPrefix, limit = 10)
                                    }.getOrDefault(emptyList())
                                    if (matchingAuthors.isNotEmpty()) {
                                        val hitRates = runCatching {
                                            api.authorHitRates(limit = 500, minPosts = 20)
                                        }.getOrDefault(emptyList())
                                        val hitRateByAuthor = hitRates.associateBy { it.name.lowercase() }
                                        val topMatches = matchingAuthors.sortedWith(
                                            compareByDescending<DawngasmAuthorEntry> {
                                                hitRateByAuthor[it.author.lowercase()]?.pctAboveP90 ?: -1.0
                                            }.thenByDescending {
                                                hitRateByAuthor[it.author.lowercase()]?.pctAboveP99 ?: -1.0
                                            }.thenByDescending { it.count },
                                        ).take(5).map { entry ->
                                            val hr = hitRateByAuthor[entry.author.lowercase()]
                                            if (hr != null) authorHitRateToArtist(hr) else authorToArtist(entry.author, entry.count)
                                        }
                                        add(
                                            StandardFeedItem.Section(
                                                id = "search-authors",
                                                title = "Authors",
                                                items = topMatches,
                                            ),
                                        )
                                    }
                                }
                                val tagPrefix = parsed.text
                                if (!tagPrefix.isNullOrBlank()) {
                                    val matchingTags = runCatching {
                                        api.tags(prefix = tagPrefix, limit = 12)
                                    }.getOrDefault(emptyList())
                                    if (matchingTags.isNotEmpty()) {
                                        add(
                                            StandardFeedItem.Categories(
                                                id = "search-tags",
                                                title = "Tags",
                                                layout = StandardFeedItem.Layout.Grid,
                                                categories = matchingTags.map { tagCategory("search-all-tag", it) },
                                            ),
                                        )
                                    }
                                }
                            } else if (isFirstPage && trimmed.isEmpty()) {
                                add(
                                    StandardFeedItem.Categories(
                                        id = "search-audiences",
                                        title = "Audience",
                                        layout = StandardFeedItem.Layout.Grid,
                                        categories = audienceCategories("search-aud"),
                                    ),
                                )
                                val topTags = getTopTags().filter { it.tag.lowercase() !in AUDIENCE_TAG_KEYS }
                                if (topTags.isNotEmpty()) {
                                    add(
                                        StandardFeedItem.Categories(
                                            id = "search-browse-tags",
                                            title = "Popular Tags",
                                            layout = StandardFeedItem.Layout.Grid,
                                            categories = topTags.take(12).map { tagCategory("search-popular-tag", it) },
                                        ),
                                    )
                                }
                            }
                            result.response.rows.forEach {
                                add(StandardFeedItem.Media(it.toTrack(result.query.hosts, shouldClean)))
                            }
                        }
                        items.toFeedPage(nextCursor = result.nextCursor, buttons = result.buttons)
                    }
                }
            }
        }
    }

    tracks {
        load { requested ->
            api.post(requested.id).toTrack(activeHosts(), cleanTitles.value)
        }
        stream { track, streamable ->
            val host = streamable.extras["host"] ?: track.extras["primary_host"]
                ?: throw EchoError.Custom("missing_host", "No audio host for streamable ${streamable.id}").asException()
            val pageUrl = streamable.extras["url"] ?: track.extras["primary_url"]
                ?: throw EchoError.Custom("missing_url", "No audio URL for streamable ${streamable.id}").asException()
            val resolved = extractors.resolve(host, pageUrl)
            resolved.url.toStreamMedia(
                headers = resolved.headers,
                mimeType = resolved.mimeType,
            )
        }
        feed { track ->
            page { _, _ ->
                val similar = api.similar(track.id, limit = 20)
                val shouldClean = cleanTitles.value
                if (similar.isEmpty()) {
                    emptyList<StandardFeedItem>().toFeedPage()
                } else {
                    listOf(
                        StandardFeedItem.TrackList(
                            id = "similar:${track.id}",
                            title = "Similar Audios",
                            tracks = similar.map { it.toTrack(shouldClean) },
                        ),
                    ).toFeedPage()
                }
            }
        }
    }

    artists {
        load { requested ->
            val name = requested.id.removePrefix("u/").ifBlank { requested.name }
            authorToArtist(name)
        }
        feed { artist ->
            tabs("top" to "Top", "new" to "Newest")
            page { tab, cursor ->
                val authorName = artist.id.removePrefix("u/")
                val sort = if (tab?.id == "new") "new" else "top"
                val shouldClean = cleanTitles.value
                val ref = FeedRef(
                    id = "author:$authorName",
                    title = "u/$authorName",
                    extras = mapOf("sort" to sort),
                )
                val result = executeSearch(
                    baseRef = ref,
                    rawText = null,
                    feedQuery = null,
                    baseSort = sort,
                    baseAuthor = authorName,
                    cursor = cursor,
                    placeholder = "Filter u/$authorName...",
                )
                result.response.rows
                    .map { StandardFeedItem.Media(it.toTrack(result.query.hosts, shouldClean)) }
                    .toFeedPage(nextCursor = result.nextCursor, buttons = result.buttons)
            }
        }
    }

    radio {
        from { item, _ ->
            radio(id = "similar:${item.id}", title = "Similar to ${item.title ?: item.id}") {
                extra("seed", item.id)
            }
        }
        tracks { station, _ ->
            val seedId = station.extras["seed"] ?: station.id.removePrefix("similar:")
            val shouldClean = cleanTitles.value
            api.similar(seedId, limit = 30)
                .map { it.toTrack(shouldClean) }
                .toFeedPage()
        }
    }

    actions {
        share { item ->
            when (item) {
                is Track -> item.extras["reddit_url"] ?: "https://www.reddit.com/comments/${item.id}"
                is Artist -> "https://www.reddit.com/u/${item.id.removePrefix("u/")}"
                is FeedRef -> when {
                    item.id.startsWith("subreddit:") ->
                        "https://www.reddit.com/r/${item.id.removePrefix("subreddit:")}"
                    item.id.startsWith("tag:") ->
                        "https://dawngasm.dawnusedyeet.workers.dev/search?tags=${item.id.removePrefix("tag:")}"
                    else -> "https://dawngasm.dawnusedyeet.workers.dev/"
                }
                else -> "https://dawngasm.dawnusedyeet.workers.dev/"
            }
        }
    }

    links {
        resolve { url ->
            val postId = extractRedditPostId(url) ?: return@resolve null
            DeepLinkTarget.Media(track(postId, postId))
        }
    }
}
