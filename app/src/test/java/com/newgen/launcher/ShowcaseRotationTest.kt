package com.newgen.launcher

import com.newgen.launcher.ShowcaseRotation.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShowcaseRotationTest {
    @Test fun playbackTimeExcludesStartupAndBufferingButStillRotatesArtwork() {
        val clock = ShowcaseRotation()
        fun mode(loading: Boolean, active: Boolean = true) =
            ShowcaseRotation.mode(true, true, false, active, false, playbackTime = true, waitingForVideo = loading)
        clock.update(0, 15_000, mode(true, false), restart = true)
        clock.update(400, 15_000, mode(true))
        assertNull(clock.deadline)
        clock.update(5_000, 15_000, mode(false))
        assertEquals(20_000L, clock.deadline)
        clock.update(7_000, 15_000, mode(true))
        assertNull(clock.deadline)
        clock.update(10_000, 15_000, mode(false))
        assertEquals(23_000L, clock.deadline)
        clock.update(23_000, 15_000, mode(false, false), restart = true)
        assertEquals(38_000L, clock.deadline)
        assertEquals(Mode.FULLSCREEN, ShowcaseRotation.mode(true, true, false, true, false,
            playbackTime = false, waitingForVideo = true))
    }

    @Test fun fullscreenIgnoresHiddenFocusAndRunningPreviews() {
        for (preview in listOf(true, false)) for (focus in listOf(true, false)) {
            assertEquals(Mode.FULLSCREEN, ShowcaseRotation.mode(true, true, false, preview, focus))
        }
    }

    @Test fun manualPlaybackAndBackgroundNeverRotate() {
        for (fullscreen in listOf(true, false)) {
            assertEquals(Mode.PAUSED, ShowcaseRotation.mode(true, fullscreen, true, false, false))
            assertEquals(Mode.PAUSED, ShowcaseRotation.mode(false, fullscreen, false, true, false))
        }
        assertEquals(Mode.PAUSED, ShowcaseRotation.mode(true, false, false, true, false))
        assertEquals(Mode.PAUSED, ShowcaseRotation.mode(true, false, false, false, true))
        assertEquals(Mode.HOME, ShowcaseRotation.mode(true, false, false, false, false))
    }

    @Test fun entryAndBrowsingGiveAFullIntervalWhileBufferingAndFocusEventsDoNotExtendIt() {
        val clock = ShowcaseRotation()
        clock.update(0, 15_000, Mode.HOME)
        clock.update(3_000, 15_000, Mode.PAUSED)
        clock.update(4_000, 15_000, Mode.FULLSCREEN, restart = true)
        assertEquals(19_000L, clock.deadline)
        clock.update(7_000, 15_000, Mode.FULLSCREEN)
        clock.update(17_000, 15_000, Mode.FULLSCREEN)
        assertEquals(19_000L, clock.deadline)
        clock.update(18_000, 15_000, Mode.FULLSCREEN, restart = true)
        assertEquals(33_000L, clock.deadline)
    }

    @Test fun pausedHomeResumesWithTimeRemainingAndIntervalChangesResetTheClock() {
        val clock = ShowcaseRotation()
        clock.update(0, 15_000, Mode.HOME)
        clock.update(10_000, 15_000, Mode.PAUSED)
        assertNull(clock.deadline)
        clock.update(30_000, 15_000, Mode.PAUSED)
        clock.update(40_000, 15_000, Mode.HOME)
        assertEquals(45_000L, clock.deadline)
        clock.update(41_000, 30_000, Mode.HOME)
        assertEquals(71_000L, clock.deadline)
    }
}
