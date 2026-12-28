package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.models.Capability
import dev.brahmkshatriya.echo.models.PartialDate
import dev.brahmkshatriya.echo.testing.EchoTestConfig
import dev.brahmkshatriya.echo.testing.test
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class DawngasmExtensionTest {
    private fun EchoTestConfig.configureDawngasm() {
        id = "dawngasm"
        packageId = "dev.brahmkshatriya.echo.extension.dawngasm"
        name = "Dawngasm"
        version = "1.0.0"
        permissions {
            http(
                "dawngasm.dawnusedyeet.workers.dev",
                "soundgasm.net",
                "www.soundgasm.net",
                "media.soundgasm.net",
                "whyp.it",
                "www.whyp.it",
                "cdn.whyp.it",
                "audiochan.com",
                "www.audiochan.com",
                "api.audiochan.com",
                "stream.audiochan.com",
            )
            webView("audiochan.com", "*.audiochan.com")
            storage()
        }
    }

    @Test
    fun capabilitiesAreRegistered() = runTest(timeout = 30.seconds) {
        dawngasm.test(start = true, configure = { configureDawngasm() }) {
            assertTrue(Capability.HomeFeed in extension.capabilities)
            assertTrue(Capability.SearchFeed in extension.capabilities)
            assertTrue(Capability.QuickSearch in extension.capabilities)
            assertTrue(Capability.TrackLoad in extension.capabilities)
            assertTrue(Capability.TrackStream in extension.capabilities)
            assertTrue(Capability.TrackFeed in extension.capabilities)
            assertTrue(Capability.ArtistLoad in extension.capabilities)
            assertTrue(Capability.ArtistFeed in extension.capabilities)
            assertTrue(Capability.Radio in extension.capabilities)
            assertTrue(Capability.Share in extension.capabilities)
        }
    }

    @Test
    fun clearCacheActionShowsMessage() = runTest(timeout = 30.seconds) {
        dawngasm.test(start = true, configure = { configureDawngasm() }) {
            extension.invokeSettingAction("clear_cache")
            assertTrue(messages.any { it.text == "Stream cache cleared" })
        }
    }

    @Test
    fun parseSoundgasmExtractsStreamUrl() {
        val jPlayerHtml = """
            $("#jquery_jplayer_1").jPlayer({
                ready: function () {
                    $(this).jPlayer("setMedia", {
                        m4a: "https://media.soundgasm.net/sounds/abc123.m4a"
                    });
                }
            });
        """.trimIndent()
        assertEquals(
            "https://media.soundgasm.net/sounds/abc123.m4a",
            AudioExtractors.parseSoundgasm(jPlayerHtml),
        )

        val directHtml = """<source src="https://media.soundgasm.net/sounds/xyz789.mp3">"""
        assertEquals(
            "https://media.soundgasm.net/sounds/xyz789.mp3",
            AudioExtractors.parseSoundgasm(directHtml),
        )
        assertNull(AudioExtractors.parseSoundgasm("<html><body>no audio</body></html>"))
    }

    @Test
    fun parseWhypHandlesEscapedAndFlacUrls() {
        val escaped = """{"url":"https:\/\/cdn.whyp.it\/12345678-1234-1234-1234-1234567890ab.mp3?expires=1\u0026token=abc"}"""
        assertEquals(
            "https://cdn.whyp.it/12345678-1234-1234-1234-1234567890ab.mp3?expires=1&token=abc",
            AudioExtractors.parseWhyp(escaped),
        )

        val unicodeSlashes = """https:\u002F\u002Fcdn.whyp.it\u002F12345678-1234-1234-1234-1234567890ab.flac"""
        assertEquals(
            "https://cdn.whyp.it/12345678-1234-1234-1234-1234567890ab.flac",
            AudioExtractors.parseWhyp(unicodeSlashes),
        )
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun parseAudiochanHelpersWork() {
        assertEquals("my-slug_1", AudioExtractors.parseAudiochanSlug("https://audiochan.com/a/my-slug_1"))
        assertEquals("embed123", AudioExtractors.parseAudiochanSlug("https://audiochan.com/embed/s/embed123"))

        val slugJson = """{"data":{"id":"audio-1","audioFile":{"id":"file-9","url":"https://stream.audiochan.com/x.m4a"}}}"""
        assertEquals("audio-1", AudioExtractors.parseJsonField(slugJson, "id"))
        assertEquals("file-9", AudioExtractors.parseAudiochanFileId(slugJson))
        assertEquals("https://stream.audiochan.com/x.m4a", AudioExtractors.parseAudiochanFileUrl(slugJson))

        val payload = Base64.Default.encode("""{"userAgent":"CustomUA/1.0"}""".encodeToByteArray()).trimEnd('=')
        val cookie = "foo=bar; __Secure-ac.session_data=$payload.sig"
        assertEquals("CustomUA/1.0", AudioExtractors.extractAudiochanUserAgent(cookie))
    }

    @Test
    fun parseSearchResponseAndHelpersWork() {
        val raw = """
            {
              "columns": ["id","title","subreddit","author","score","created","created_unix","audio","deleted"],
              "rows": [["n4um6h","Sample Title","gonewildaudio","Ivy_WildeVA",100,"2021-05-04 17:49:38",1620150578,[{"host":"soundgasm","url":"https://soundgasm.net/u/a/b"}],0]],
              "hasMore": true,
              "nextCursor": "cur1",
              "page": 1,
              "engine": "meili",
              "facets": { "tags": { "f4m": 120, "asmr": 45 } }
            }
        """.trimIndent()
        val parsed = parseSearchResponse(Json.parseToJsonElement(raw).jsonObject)
        assertEquals(1, parsed.rows.size)
        assertTrue(parsed.hasMore)
        assertEquals("cur1", parsed.nextCursor)
        assertEquals("meili", parsed.engine)
        assertEquals("soundgasm", parsed.rows.first().audio.first().host)
        assertEquals(mapOf("f4m" to 120, "asmr" to 45), parsed.tagFacets)
        assertEquals(PartialDate(2021, 5, 4), parsePartialDate("2021-05-04 17:49:38"))
        assertEquals("n4um6h", extractRedditPostId("https://www.reddit.com/r/gonewildaudio/comments/n4um6h/title/"))
    }

    @Test
    fun parseSearchQuerySupportsMixedDirectivesAndText() {
        val parsed = parseSearchQuery(
            """[F4M] -[m4f] tag:"script fill" -tag:cnc #ramblefap coffee morning r/gonewildaudio u/Ivy_WildeVA host:soundgasm -host:audiochan sort:new window:6m kind:title deleted:1""",
        )
        assertEquals("coffee morning", parsed.text)
        assertEquals(listOf("f4m", "script fill", "ramblefap"), parsed.tags)
        assertEquals(listOf("m4f", "cnc"), parsed.excludeTags)
        assertEquals(setOf("soundgasm"), parsed.hosts)
        assertEquals(setOf("audiochan"), parsed.excludeHosts)
        assertEquals("gonewildaudio", parsed.subreddit)
        assertEquals("Ivy_WildeVA", parsed.author)
        assertEquals("new", parsed.sort)
        assertEquals("6m", parsed.window)
        assertEquals("title", parsed.kind)
        assertEquals("1", parsed.showDeleted)
    }

    @Test
    fun parseSearchQueryKeepsPlainTextAndIgnoresUnknownDirectives() {
        val parsed = parseSearchQuery("soft comforting rain sort:invalid host:unknown")
        assertEquals("soft comforting rain sort:invalid host:unknown", parsed.text)
        assertTrue(parsed.tags.isEmpty())
        assertTrue(parsed.excludeTags.isEmpty())
        assertNull(parsed.sort)
        assertTrue(parsed.hosts.isEmpty())
    }

    @Test
    fun splitRedditTitleAndFormatCountWork() {
        val split = splitRedditTitle("[F4M] Big Sis Lets You In Her Tent [Fdom] [Comfort] [ASMR]")
        assertEquals("Big Sis Lets You In Her Tent", split.displayTitle)
        assertEquals("F4M", split.audience)
        assertEquals(listOf("Fdom", "Comfort", "ASMR"), split.extractedTags)

        val fallback = splitRedditTitle("[F4M] [Only Tags]")
        assertEquals("[F4M] [Only Tags]", fallback.displayTitle)
        assertEquals("F4M", fallback.audience)

        assertEquals("420", formatCount(420L))
        assertEquals("1.5k", formatCount(1_540L))
        assertEquals("2k", formatCount(2_000L))
        assertEquals("200.2k", formatCount(200_230L))
        assertEquals("1.2M", formatCount(1_234_567L))

        assertEquals("F4M • r/gonewildaudio • 24.9k", formatSubtitle("gonewildaudio", 24_904L, listOf("soundgasm"), "F4M"))
    }

    @Test
    fun parseAuthorHitRateResponseAndMappingWork() {
        val raw = """
            {
              "columns": ["name", "posts", "above_p90", "pct_above_p90", "above_p99", "pct_above_p99"],
              "rows": [
                ["Ivy_WildeVA", 223, 221, 99.1, 189, 84.8],
                ["lilyp3tal", 25, 24, 96.0, 0, 0.0]
              ]
            }
        """.trimIndent()
        val parsed = parseAuthorHitRateResponse(Json.parseToJsonElement(raw).jsonObject)
        assertEquals(2, parsed.size)
        assertEquals("Ivy_WildeVA", parsed[0].name)
        assertEquals("99.1% p90 • 84.8% p99 • 223 posts", authorHitRateToArtist(parsed[0]).subtitle)
        assertEquals("96% p90 • 25 posts", authorHitRateToArtist(parsed[1]).subtitle)
    }
}
