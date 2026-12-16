package com.newgen.launcher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TitleTest {

    private fun title(
        genres: List<String> = listOf("Drama"),
        year: String = "1994",
        runtime: String = "",
        trailer: String? = null,
        logo: String? = null,
    ) = Title(
        id = "tt0111161",
        type = "movie",
        name = "The Shawshank Redemption",
        background = "https://example.com/background.jpg",
        year = year,
        rating = "9.3",
        description = "Two imprisoned men bond over a number of years.",
        genres = genres,
        trailer = trailer,
        logo = logo,
        runtime = runtime,
    )

    private fun trailerIdOf(json: String): String? = Title.trailerOf(JSONObject(json))

    // trailerOf

    @Test fun alternateTrailersAreValidDistinctAndBounded() {
        val json = title().toJson().put("trailerStreams", org.json.JSONArray("""[
            {"ytId":"AAAAAAAAAAA"},{"ytId":"AAAAAAAAAAA"},{"ytId":"bad"},
            {"ytId":"BBBBBBBBBBB","type":"Interview"},{"ytId":"CCCCCCCCCCC"}
        ]""")).put("trailers", org.json.JSONArray("""[
            {"type":"Clip","source":"DDDDDDDDDDD"},{"type":"Trailer","source":"EEEEEEEEEEE"},
            {"type":"Trailer","source":"FFFFFFFFFFF"}
        ]"""))
        val item = Title.fromCinemeta(json, "movie")!!
        assertEquals("AAAAAAAAAAA", item.trailer)
        assertEquals(listOf("CCCCCCCCCCC", "EEEEEEEEEEE"), item.alternateTrailers)
        assertEquals(item, Title.fromCache(item.toJson()))
        val old = item.toJson().apply { remove("alternateTrailers") }
        assertEquals(emptyList<String>(), Title.fromCache(old).alternateTrailers)
    }

    @Test fun failedVideosFallBackOnceEachThenDisappear() {
        val videos = TrailerAvailability()
        val item = title(trailer = "AAAAAAAAAAA").copy(alternateTrailers = listOf("BBBBBBBBBBB", "CCCCCCCCCCC"))
        for (id in listOf("AAAAAAAAAAA", "BBBBBBBBBBB", "CCCCCCCCCCC")) {
            assertEquals(id, videos.forTitle(item))
            videos.failed(id)
        }
        assertNull(videos.forTitle(item))
    }

    @Test fun automaticFullscreenSkipsMissingAndFailedVideosAndWraps() {
        val videos = TrailerAvailability()
        val items = listOf(title(trailer = "AAAAAAAAAAA"), title(), title(trailer = "BBBBBBBBBBB"),
            title(trailer = "AAAAAAAAAAA"), title(trailer = "CCCCCCCCCCC"))
        videos.failed("BBBBBBBBBBB")
        assertEquals(4, videos.nextIndex(items, 0, preferVideo = true))
        assertEquals(0, videos.nextIndex(items, 4, preferVideo = true))
        assertEquals(1, videos.nextIndex(items, 0, preferVideo = false))
        videos.stoppedPreview = "CCCCCCCCCCC"
        assertEquals(1, videos.nextIndex(items, 0, preferVideo = true))
        assertEquals(0, videos.nextIndex(listOf(title()), 0, preferVideo = true))
    }

    @Test
    fun `trailerOf takes the ytId from trailerStreams`() {
        assertEquals("dQw4w9WgXcQ", trailerIdOf("""{"trailerStreams":[{"ytId":"dQw4w9WgXcQ"}]}"""))
    }

    @Test
    fun `trailerOf prefers trailerStreams over trailers`() {
        val json = """{"trailerStreams":[{"ytId":"dQw4w9WgXcQ"}],"trailers":[{"source":"AAAAAAAAAAA","type":"Trailer"}]}"""
        assertEquals("dQw4w9WgXcQ", trailerIdOf(json))
    }

    @Test
    fun `trailerOf prefers a Trailer entry over other types`() {
        val json = """{"trailers":[
            {"source":"AAAAAAAAAAA","type":"Clip"},
            {"source":"BBBBBBBBBBB","type":"Trailer"},
            {"source":"CCCCCCCCCCC","type":"Teaser"}]}"""
        assertEquals("BBBBBBBBBBB", trailerIdOf(json))
    }

    @Test
    fun `trailerOf falls back to the first valid entry of another type`() {
        val json = """{"trailers":[
            {"source":"not a valid id","type":"Clip"},
            {"source":"AAAAAAAAAAA","type":"Clip"},
            {"source":"CCCCCCCCCCC","type":"Teaser"}]}"""
        assertEquals("AAAAAAAAAAA", trailerIdOf(json))
    }

    @Test
    fun `trailerOf skips invalid trailerStreams ids and takes the next valid one`() {
        val json = """{"trailerStreams":[
            {"ytId":"abc'defghij"},
            {"ytId":"<abcdefghij"},
            {"ytId":"0123456789"},
            {"ytId":""},
            {"ytId":"a-b_c-d_e-f"}]}"""
        assertEquals("a-b_c-d_e-f", trailerIdOf(json))
    }

    @Test
    fun `trailerOf skips invalid trailers sources and takes the next valid Trailer`() {
        val json = """{"trailers":[
            {"source":"abc'defghij","type":"Trailer"},
            {"source":"ZZZZZZZZZZZZ","type":"Trailer"},
            {"source":"XYZ_abc-123","type":"Trailer"}]}"""
        assertEquals("XYZ_abc-123", trailerIdOf(json))
    }

    @Test
    fun `trailerOf uses trailers when every trailerStreams id is invalid`() {
        val json = """{"trailerStreams":[{"ytId":"short"}],"trailers":[{"source":"AAAAAAAAAAA","type":"Trailer"}]}"""
        assertEquals("AAAAAAAAAAA", trailerIdOf(json))
    }

    @Test
    fun `trailerOf returns null when nothing usable is there`() {
        assertNull(trailerIdOf("{}"))
        assertNull(trailerIdOf("""{"trailerStreams":[],"trailers":[]}"""))
        assertNull(trailerIdOf("""{"trailerStreams":[{"ytId":"nope"}],"trailers":[{"source":"","type":"Trailer"}]}"""))
    }

    // runtimeLabel

    @Test
    fun `runtimeLabel splits minutes into hours`() {
        assertEquals("1H 49M", title(runtime = "109 min").runtimeLabel())
    }

    @Test
    fun `runtimeLabel shows runtimes under an hour in minutes`() {
        assertEquals("45M", title(runtime = "45 min").runtimeLabel())
    }

    @Test
    fun `runtimeLabel is empty for blank or unreadable runtimes`() {
        assertEquals("", title(runtime = "").runtimeLabel())
        assertEquals("", title(runtime = "   ").runtimeLabel())
        assertEquals("", title(runtime = "n/a").runtimeLabel())
    }

    // genreLine

    @Test
    fun `genreLine joins the first two genres and the year`() {
        val line = title(genres = listOf("Drama", "Crime", "Thriller"), year = "2024").genreLine()
        assertEquals("Drama  •  Crime  •  2024", line)
    }

    @Test
    fun `genreLine leaves out a blank year and missing genres`() {
        assertEquals("Drama", title(genres = listOf("Drama"), year = "").genreLine())
        assertEquals("2024", title(genres = emptyList(), year = "2024").genreLine())
        assertEquals("", title(genres = emptyList(), year = "").genreLine())
    }

    // fromCinemeta

    @Test
    fun `fromCinemeta maps a complete catalogue entry`() {
        val o = JSONObject("""{
            "id":"tt0111161","type":"movie","name":"The Shawshank Redemption",
            "background":"https://example.com/background.jpg","releaseInfo":"1994",
            "imdbRating":"9.3","description":" Two imprisoned men bond over a number of years. ",
            "genres":["Drama"],"runtime":"142 min","trailerStreams":[{"ytId":"dQw4w9WgXcQ"}]}""")
        assertEquals(
            title(runtime = "142 min", trailer = "dQw4w9WgXcQ"),
            Title.fromCinemeta(o, "movie"),
        )
    }

    @Test
    fun `fromCinemeta returns null without a tt id`() {
        assertNull(Title.fromCinemeta(JSONObject("""{"id":"xx0111161","name":"A","background":"b"}"""), "movie"))
        assertNull(Title.fromCinemeta(JSONObject("""{"name":"A","background":"b"}"""), "movie"))
    }

    @Test
    fun `fromCinemeta returns null without a name`() {
        assertNull(Title.fromCinemeta(JSONObject("""{"id":"tt0111161","background":"b"}"""), "movie"))
    }

    @Test
    fun `fromCinemeta returns null without a background`() {
        assertNull(Title.fromCinemeta(JSONObject("""{"id":"tt0111161","name":"A"}"""), "movie"))
    }

    // toJson / fromCache

    @Test
    fun `toJson then fromCache gives an equal Title`() {
        val full = title(genres = listOf("Crime", "Drama"), runtime = "49 min", trailer = "abcDEF12345", logo = "https://example.com/logo.png")
        assertEquals(full, Title.fromCache(full.toJson()))
    }

    @Test
    fun `toJson then fromCache gives an equal Title without trailer or logo`() {
        val bare = title(genres = emptyList(), year = "")
        assertEquals(bare, Title.fromCache(bare.toJson()))
    }

    @Test
    fun `fromCache drops a cached trailer that is not a YouTube id`() {
        val json = title(trailer = "abcDEF12345").toJson().put("trailer", "abc'defghij")
        assertNull(Title.fromCache(json).trailer)
    }
}
