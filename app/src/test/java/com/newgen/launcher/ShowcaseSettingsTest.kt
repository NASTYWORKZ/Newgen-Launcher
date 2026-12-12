package com.newgen.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShowcaseSettingsTest {

    @Test
    fun `sanitized drops a genre the show type does not offer`() {
        // Reality-TV is only in the series genre list, so movies do not offer it.
        val s = ShowcaseSettings(show = ShowcaseSettings.Show.MOVIES, genre = "Reality-TV")
        assertNull(s.sanitized().genre)
    }

    @Test
    fun `sanitized keeps a genre the show type offers`() {
        val movieGenre = ShowcaseSettings(show = ShowcaseSettings.Show.MOVIES, genre = "Drama")
        assertEquals(movieGenre, movieGenre.sanitized())
        val seriesGenre = ShowcaseSettings(show = ShowcaseSettings.Show.ALL, genre = "Talk-Show")
        assertEquals("Talk-Show", seriesGenre.sanitized().genre)
    }

    @Test
    fun `cacheKey holds only letters, digits and underscores`() {
        val fileSafe = Regex("[A-Za-z0-9_]+")
        for (genre in listOf("Sci-Fi", "Reality-TV", "Film Noir / Drama & Co.")) {
            val key = ShowcaseSettings(genre = genre).cacheKey()
            assertTrue("unsafe cache key: $key", fileSafe.matches(key))
        }
    }

    @Test
    fun `cacheKey removes punctuation from the genre`() {
        assertEquals("ALL_POPULAR_SciFi", ShowcaseSettings(genre = "Sci-Fi").cacheKey())
    }

    @Test
    fun `cacheKey differs between selections`() {
        val keys = listOf(
            ShowcaseSettings(),
            ShowcaseSettings(genre = "Action"),
            ShowcaseSettings(genre = "Drama"),
            ShowcaseSettings(show = ShowcaseSettings.Show.MOVIES),
            ShowcaseSettings(list = ShowcaseSettings.ListKind.TOP),
        ).map { it.cacheKey() }
        assertEquals(keys.size, keys.distinct().size)
    }

    @Test
    fun `cacheKey ignores the genre for the New list`() {
        assertEquals(
            ShowcaseSettings(list = ShowcaseSettings.ListKind.NEW).cacheKey(),
            ShowcaseSettings(list = ShowcaseSettings.ListKind.NEW, genre = "Drama").cacheKey(),
        )
    }
}
