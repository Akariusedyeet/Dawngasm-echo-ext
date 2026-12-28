package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.Extension
import dev.brahmkshatriya.echo.dsl.EchoStorage
import dev.brahmkshatriya.echo.dsl.extension
import dev.brahmkshatriya.echo.models.Artist
import dev.brahmkshatriya.echo.models.ChoiceOption
import dev.brahmkshatriya.echo.models.DeepLinkTarget
import dev.brahmkshatriya.echo.models.EchoError
import dev.brahmkshatriya.echo.models.FeedRef
import dev.brahmkshatriya.echo.models.ItemAction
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

@Extension("dawngasm")
val dawngasm = extension {
    val enabledHostsSetting by settings.multiChoice(
        key = "enabled_hosts",
        title = "Audio Hosts",
        options = listOf(
            ChoiceOption("soundgasm", "Soundgasm"),
            ChoiceOption("whyp", "Whyp"),
            ChoiceOption("audiochan", "Audiochan"),
        ),
        default = SUPPORTED_HOSTS.toSet(),
        summary = "Filter results and playback links to selected hosts.",
    )
    val defaultWindow by settings.choice(
        key = "default_window",
        title = "Top Time Window",
        options = listOf(
            ChoiceOption("all", "All Time"),
            ChoiceOption("year", "Past Year"),
            ChoiceOption("6m", "Past 6 Months"),
            ChoiceOption("month", "Past Month"),
        ),
        default = "all",
        summary = "Time window applied to the Top tab.",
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
        default = true,
        summary = "Use /quick for search queries (falls back to /search if unavailable).",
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

    fun activeHosts(): Set<String> =
        enabledHostsSetting.value.filter { it in HOST_DISPLAY_NAMES }.toSet()
            .ifEmpty { SUPPORTED_HOSTS.toSet() }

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
                val limit = pageSize.value
                when (tab?.id) {
                    "top" -> {
                        val res = api.search(
                            hosts = hosts,
                            sort = "top",
                            window = defaultWindow.value,
                            limit = limit,
                            after = cursor,
                        )
                        res.rows.map { StandardFeedItem.Media(it.toTrack(hosts)) }
                            .toFeedPage(nextCursor = if (res.hasMore) res.nextCursor else null)
                    }

                    "new" -> {
                        val res = api.search(
                            hosts = hosts,
                            sort = "new",
                            limit = limit,
                            after = cursor,
                        )
                        res.rows.map { StandardFeedItem.Media(it.toTrack(hosts)) }
                            .toFeedPage(nextCursor = if (res.hasMore) res.nextCursor else null)
                    }

                    "browse" -> {
                        val subs = api.subreddits(limit = 40)
                        val tags = api.tags(limit = 50)
                        val items = buildList {
                            if (subs.isNotEmpty()) {
                                add(
                                    StandardFeedItem.Categories(
                                        id = "browse-subreddits",
                                        title = "Subreddits",
                                        layout = StandardFeedItem.Layout.Grid,
                                        categories = subs.map { sub ->
                                            StandardFeedItem.Category(
                                                id = "sub:${sub.subreddit}",
                                                title = "r/${sub.subreddit}",
                                                subtitle = "${sub.count} posts",
                                                feed = FeedRef(
                                                    id = "subreddit:${sub.subreddit}",
                                                    title = "r/${sub.subreddit}",
                                                ),
                                            )
                                        },
                                    ),
                                )
                            }
                            if (tags.isNotEmpty()) {
                                add(
                                    StandardFeedItem.Categories(
                                        id = "browse-tags",
                                        title = "Popular Tags",
                                        layout = StandardFeedItem.Layout.Grid,
                                        categories = tags.map { tag ->
                                            StandardFeedItem.Category(
                                                id = "tag:${tag.tag}",
                                                title = tag.tag,
                                                subtitle = "${tag.count} posts",
                                                feed = FeedRef(
                                                    id = "tag:${tag.tag}",
                                                    title = tag.tag,
                                                ),
                                            )
                                        },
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
                        val topTags = api.tags(limit = 20)
                        val items = buildList {
                            if (trending.rows.isNotEmpty()) {
                                add(
                                    StandardFeedItem.TrackList(
                                        id = "trending-month",
                                        title = "Trending This Month",
                                        tracks = trending.rows.map { it.toTrack(hosts) },
                                    ),
                                )
                            }
                            if (recent.rows.isNotEmpty()) {
                                add(
                                    StandardFeedItem.TrackList(
                                        id = "recent",
                                        title = "Recently Posted",
                                        tracks = recent.rows.map { it.toTrack(hosts) },
                                    ),
                                )
                            }
                            if (topTags.isNotEmpty()) {
                                add(
                                    StandardFeedItem.Categories(
                                        id = "popular-tags",
                                        title = "Popular Tags",
                                        categories = topTags.map { tag ->
                                            StandardFeedItem.Category(
                                                id = "home-tag:${tag.tag}",
                                                title = tag.tag,
                                                subtitle = "${tag.count} posts",
                                                feed = FeedRef(
                                                    id = "tag:${tag.tag}",
                                                    title = tag.tag,
                                                ),
                                            )
                                        },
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
            tabs(
                "top" to "Top",
                "new" to "New",
                "month" to "This Month",
                "year" to "This Year",
            )
            page { tab, cursor ->
                val hosts = activeHosts()
                val sort = if (tab?.id == "new") "new" else "top"
                val window = when (tab?.id) {
                    "month" -> "month"
                    "year" -> "year"
                    else -> "all"
                }
                val res = when {
                    ref.id.startsWith("subreddit:") -> api.search(
                        subreddit = ref.id.removePrefix("subreddit:"),
                        hosts = hosts,
                        sort = sort,
                        window = window,
                        limit = pageSize.value,
                        after = cursor,
                    )

                    ref.id.startsWith("tag:") -> api.search(
                        tags = listOf(ref.id.removePrefix("tag:")),
                        hosts = hosts,
                        sort = sort,
                        window = window,
                        limit = pageSize.value,
                        after = cursor,
                    )

                    else -> throw EchoError.Custom("not_found", "Unknown feed: ${ref.id}").asException()
                }
                res.rows.map { StandardFeedItem.Media(it.toTrack(hosts)) }
                    .toFeedPage(nextCursor = if (res.hasMore) res.nextCursor else null)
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
                    val items = api.suggest(trimmed)
                    buildList {
                        add(QuickSearchItem.Query(trimmed))
                        items.forEach { add(QuickSearchItem.Media(it.toTrack())) }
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
                val hosts = activeHosts()
                val pageNum = cursor?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                val limit = pageSize.value

                when (tab?.id) {
                    "artists" -> {
                        val authors = api.authors(prefix = trimmed.ifEmpty { null }, limit = 30)
                        authors.map { StandardFeedItem.Media(authorToArtist(it.author, it.count)) }
                            .toFeedPage()
                    }

                    "tags" -> {
                        val tags = api.tags(prefix = trimmed.ifEmpty { null }, limit = 40)
                        if (tags.isEmpty()) {
                            emptyList<StandardFeedItem>().toFeedPage()
                        } else {
                            listOf(
                                StandardFeedItem.Categories(
                                    id = "search-tags-grid",
                                    title = "Tags",
                                    layout = StandardFeedItem.Layout.Grid,
                                    categories = tags.map { tag ->
                                        StandardFeedItem.Category(
                                            id = "search-tag:${tag.tag}",
                                            title = tag.tag,
                                            subtitle = "${tag.count} posts",
                                            feed = FeedRef(id = "tag:${tag.tag}", title = tag.tag),
                                        )
                                    },
                                ),
                            ).toFeedPage()
                        }
                    }

                    "tracks" -> {
                        val res = if (preferQuickSearch.value && trimmed.isNotEmpty()) {
                            api.quickSearch(
                                text = trimmed,
                                hosts = hosts,
                                limit = limit,
                                page = pageNum,
                            )
                        } else {
                            api.search(
                                text = trimmed.ifEmpty { null },
                                hosts = hosts,
                                sort = if (trimmed.isNotEmpty()) "relevance" else "top",
                                limit = limit,
                                page = pageNum,
                            )
                        }
                        val next = if (res.hasMore) (pageNum + 1).toString() else null
                        res.rows.map { StandardFeedItem.Media(it.toTrack(hosts)) }
                            .toFeedPage(nextCursor = next)
                    }

                    else -> {
                        val res = if (preferQuickSearch.value && trimmed.isNotEmpty()) {
                            api.quickSearch(
                                text = trimmed,
                                hosts = hosts,
                                limit = limit,
                                page = pageNum,
                            )
                        } else {
                            api.search(
                                text = trimmed.ifEmpty { null },
                                hosts = hosts,
                                sort = if (trimmed.isNotEmpty()) "relevance" else "top",
                                limit = limit,
                                page = pageNum,
                            )
                        }
                        val items = buildList {
                            if (pageNum == 1 && trimmed.isNotEmpty()) {
                                val matchingAuthors = runCatching {
                                    api.authors(prefix = trimmed, limit = 5)
                                }.getOrDefault(emptyList())
                                if (matchingAuthors.isNotEmpty()) {
                                    add(
                                        StandardFeedItem.Section(
                                            id = "search-authors",
                                            title = "Authors",
                                            items = matchingAuthors.map { authorToArtist(it.author, it.count) },
                                        ),
                                    )
                                }
                                val matchingTags = runCatching {
                                    api.tags(prefix = trimmed, limit = 8)
                                }.getOrDefault(emptyList())
                                if (matchingTags.isNotEmpty()) {
                                    add(
                                        StandardFeedItem.Categories(
                                            id = "search-tags",
                                            title = "Tags",
                                            layout = StandardFeedItem.Layout.Grid,
                                            categories = matchingTags.map { tag ->
                                                StandardFeedItem.Category(
                                                    id = "search-all-tag:${tag.tag}",
                                                    title = tag.tag,
                                                    subtitle = "${tag.count} posts",
                                                    feed = FeedRef(id = "tag:${tag.tag}", title = tag.tag),
                                                )
                                            },
                                        ),
                                    )
                                }
                            }
                            res.rows.forEach { add(StandardFeedItem.Media(it.toTrack(hosts))) }
                        }
                        val next = if (res.hasMore) (pageNum + 1).toString() else null
                        items.toFeedPage(nextCursor = next)
                    }
                }
            }
        }
    }

    tracks {
        load { requested ->
            api.post(requested.id).toTrack(activeHosts())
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
                if (similar.isEmpty()) {
                    emptyList<StandardFeedItem>().toFeedPage()
                } else {
                    listOf(
                        StandardFeedItem.TrackList(
                            id = "similar:${track.id}",
                            title = "Similar Audios",
                            tracks = similar.map { it.toTrack() },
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
                val hosts = activeHosts()
                val sort = if (tab?.id == "new") "new" else "top"
                val res = api.search(
                    author = artist.id.removePrefix("u/"),
                    hosts = hosts,
                    sort = sort,
                    limit = pageSize.value,
                    after = cursor,
                )
                res.rows.map { StandardFeedItem.Media(it.toTrack(hosts)) }
                    .toFeedPage(nextCursor = if (res.hasMore) res.nextCursor else null)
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
            api.similar(seedId, limit = 30)
                .map { it.toTrack() }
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
