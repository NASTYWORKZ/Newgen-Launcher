package com.newgen.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShowcaseSettingsTest {
    @Test fun failedVideoCannotBecomeAReplayButtonInAnyMode() {
        val videos = TrailerAvailability()
        val id = "abcdefghijk"
        videos.stoppedPreview = id
        assertEquals(id, videos.playable(id))
        videos.failed(id)
        assertNull(videos.playable(id))
        assertNull(videos.playable(null))
        for (settings in listOf(ShowcaseSettings(), ShowcaseSettings(autoplayTrailers = true),
            ShowcaseSettings(autoplayTrailers = true, autoplaySound = true))) {
            for (blocked in listOf(false, true)) {
                assertEquals(ShowcaseSettings.TrailerAction.HIDDEN,
                    settings.trailerAction(videos.playable(id) != null, false, false, blocked))
            }
        }
    }

    @Test fun failuresSurviveBrowsingButAllowReplacementTrailersAndANewSession() {
        val videos = TrailerAvailability()
        videos.failed("abcdefghijk")
        videos.failed("lmnopqrstuv")
        assertEquals("replacement", videos.playable("replacement"))
        assertNull(videos.playable("abcdefghijk"))
        assertEquals("abcdefghijk", TrailerAvailability().playable("abcdefghijk"))
    }

    @Test fun soundAutoplayLeavesOnlyOpenBeforeAndDuringPlayback() {
        val settings = ShowcaseSettings(autoplayTrailers = true, autoplaySound = true)
        for (preview in listOf(false, true)) {
            assertEquals(ShowcaseSettings.TrailerAction.HIDDEN,
                settings.trailerAction(true, manual = false, preview = preview, blocked = false))
        }
    }

    @Test fun manualAndMutedModesKeepTheRelevantAction() {
        val manual = ShowcaseSettings()
        val muted = manual.copy(autoplayTrailers = true)
        assertEquals(ShowcaseSettings.TrailerAction.PLAY, manual.trailerAction(true, false, false, false))
        assertEquals(ShowcaseSettings.TrailerAction.PLAY, muted.trailerAction(true, false, false, false))
        assertEquals(ShowcaseSettings.TrailerAction.UNMUTE, muted.trailerAction(true, false, true, false))
        assertEquals(ShowcaseSettings.TrailerAction.STOP, muted.trailerAction(true, true, false, false))
    }

    @Test fun blockedPreviewCanBeStartedManuallyOnlyWithATrailer() {
        val settings = ShowcaseSettings(autoplayTrailers = true, autoplaySound = true)
        assertEquals(ShowcaseSettings.TrailerAction.PLAY, settings.trailerAction(true, false, false, true))
        assertEquals(ShowcaseSettings.TrailerAction.HIDDEN, settings.trailerAction(false, false, false, true))
        assertEquals(ShowcaseSettings.TrailerAction.STOP, settings.trailerAction(true, true, false, true))
    }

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
