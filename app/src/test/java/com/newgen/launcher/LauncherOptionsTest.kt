package com.newgen.launcher

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LauncherOptionsTest {
    private val backup = LauncherBackup(
        ShowcaseSettings(ShowcaseSettings.Show.TV, ShowcaseSettings.ListKind.TOP, "Drama", 60,
            musicView = false, autoplayTrailers = true, autoplaySound = true, idleSec = 0,
            motion = ShowcaseSettings.Motion.FAST, network = true, playbackTime = true, trailersOnly = true),
        listOf("org.tv.b", "org.tv.a"), setOf("org.tv.c")
    )

    @Test fun portableSettingsRoundTrip() {
        assertEquals(backup, LauncherBackup.read(backup.encode().byteInputStream()))
    }

    @Test fun oldBackupsKeepTotalTimeAndAllowArtwork() {
        val previous = JSONObject(backup.encode()).apply {
            remove("playbackTime")
            remove("trailersOnly")
        }
        val restored = LauncherBackup.read(previous.toString().byteInputStream())
        assertEquals(backup.settings.copy(playbackTime = false, trailersOnly = false), restored.settings)
    }

    @Test fun invalidImportsFailBeforeRestore() {
        for ((key, value) in listOf("format" to "other", "motion" to "INVALID", "idle" to -1,
            "genre" to "Unknown", "interval" to 0, "network" to "true", "hidden" to "oops",
            "playbackTime" to 1, "trailersOnly" to "true")) {
            val bad = JSONObject(backup.encode()).put(key, value).toString()
            assertTrue(key, runCatching { LauncherBackup.read(bad.byteInputStream()) }.isFailure)
        }
        val bad = backup.copy(favourites = listOf("__settings__"))
        assertTrue(runCatching { LauncherBackup.read(bad.encode().byteInputStream()) }.isFailure)
    }

    @Test fun oversizedBackupsRejected() {
        val input = (backup.encode() + " ".repeat(524288)).byteInputStream()
        assertThrows(IllegalArgumentException::class.java) { LauncherBackup.read(input) }
    }

    @Test fun missingAppsKeepTheirPositionsWhenVisibleTilesMove() {
        val saved = listOf("missing1", "a", "missing2", "b")
        assertEquals(listOf("missing1", "b", "missing2", "a"),
            reorderedFavourites(saved, listOf("a", "b"), 0, 1))
        assertNull(reorderedFavourites(saved, listOf("a"), 0, 1))
        assertNull(reorderedFavourites(saved, listOf("b", "a"), 0, 1))
    }

    @Test fun stableTagsCompareAsNumbers() {
        assertTrue(ReleaseCheck.newer("v1.10", "1.9"))
        assertTrue(ReleaseCheck.newer("v1.4.1", "1.4"))
        assertFalse(ReleaseCheck.newer("v1.4.0", "1.4"))
        assertFalse(ReleaseCheck.newer("1.3", "1.4"))
        assertThrows(IllegalArgumentException::class.java) { ReleaseCheck.newer("v2.0-beta", "1.4") }
    }

    @Test fun normalDefaultsKeepOldTiming() {
        val defaults = ShowcaseSettings()
        assertEquals(30, defaults.idleSec)
        assertFalse(defaults.network)
        assertEquals(220L, defaults.motion.duration(220))
        assertEquals(110L, ShowcaseSettings.Motion.FAST.duration(220))
        assertEquals(330L, ShowcaseSettings.Motion.SLOW.duration(220))
    }
}
