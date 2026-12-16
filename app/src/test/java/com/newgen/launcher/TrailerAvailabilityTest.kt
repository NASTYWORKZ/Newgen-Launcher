package com.newgen.launcher

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class TrailerAvailabilityTest {
    private fun title(id: String, video: String? = id) = Title(
        id = id, name = id, type = "movie", year = "2026", description = "",
        rating = "", genres = emptyList(), background = "", trailer = video, logo = null, runtime = "",
    )

    @Test fun remembersWorkingBackupAndForgetsItWhenBlocked() {
        val item = title("A").copy(alternateTrailers = listOf("B", "C"))
        var saved = emptyList<String>()
        val first = TrailerAvailability(saveGood = { saved = it })
        first.failed("A")
        first.played("B")
        assertEquals(listOf("B"), saved)
        val restarted = TrailerAvailability(knownGood = saved, saveGood = { saved = it })
        assertEquals("B", restarted.forTitle(item))
        restarted.failed("B", 101)
        assertEquals("A", restarted.forTitle(item))
        assertTrue(saved.isEmpty())
    }

    @Test fun memoryOfSuccessfulTrailersIsBoundedAndWritesOnlyChanges() {
        var saved = emptyList<String>()
        var writes = 0
        val videos = TrailerAvailability(saveGood = { writes++; saved = it })
        repeat(140) { videos.played("video$it") }
        videos.played("video139")
        assertEquals(140, writes)
        assertEquals((12..139).map { "video$it" }, saved)
    }

    @Test fun networkFailuresExpireButPermanentErrorsLastForSession() {
        var time = 10L
        val videos = TrailerAvailability(now = { time }, knownGood = listOf("B"))
        val item = title("A").copy(alternateTrailers = listOf("B"))
        videos.failed("B", -1)
        val permanent = listOf(2, 100, 101, 150)
        permanent.forEach { videos.failed("video$it", it) }
        time += 119_999L
        assertEquals("A", videos.forTitle(item))
        time++
        assertEquals("B", videos.forTitle(item))
        permanent.forEach { assertNull(videos.playable("video$it")) }
    }

    @Test fun prefetchAndTimerAgreeAcrossShuffleEvenWithDuplicateStreams() {
        val videos = TrailerAvailability(random = Random(54))
        val items = (0..8).map { title("title$it", "v$it") } + title("duplicate", "v2")
        var current = 0
        val history = mutableListOf<String>()
        repeat(25) {
            val item = items[current]
            videos.shown(item)
            val id = item.trailer!!
            videos.played(id)
            history.add(id)
            val next = videos.nextIndex(items, current, true)
            assertEquals(next, videos.nextIndex(items, current, true))
            assertNotEquals(id, items[next].trailer)
            current = next
        }
        assertEquals((0..8).map { "v$it" }, history.take(9))
        assertEquals(9, history.subList(8, 17).distinct().size)
        assertNotEquals(history.take(8), history.subList(9, 17))
        assertFalse(history[9] in history.subList(5, 9))
    }

    @Test fun fullscreenBrowsingWrapsSkipsMissingAndHonoursExplicitStops() {
        val videos = TrailerAvailability()
        val items = listOf(title("a"), title("b", null), title("c"), title("d"))
        videos.failed("d")
        assertEquals(2, videos.browse(items, 0, -1, true))
        assertEquals(2, videos.browse(items, 0, 1, true))
        assertEquals(3, videos.browse(items, 0, -1, false))
        videos.stoppedPreview = "c"
        assertEquals(0, videos.browse(items, 0, 1, true))
        assertEquals(0, videos.nextIndex(items, 0, true, only = true))
        assertEquals(1, videos.nextIndex(items, 0, true, only = false))
        assertEquals("c", videos.forTitle(items[2]))
    }
}
