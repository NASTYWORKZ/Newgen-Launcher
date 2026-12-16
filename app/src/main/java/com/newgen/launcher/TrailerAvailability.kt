package com.newgen.launcher

import kotlin.random.Random

/** Keep a bounded list of successful IDs locally. Only retry an unavailable video when appropriate. */
internal class TrailerAvailability(
    private val now: () -> Long = System::currentTimeMillis,
    knownGood: List<String> = emptyList(),
    private val saveGood: (List<String>) -> Unit = {},
    private val random: Random = Random.Default,
) {
    var stoppedPreview: String? = null
    private val working = knownGood.takeLast(128).toMutableSet()
    private val retryAfter = mutableMapOf<String, Long>()
    private val recent = ArrayDeque<String>()
    private val seen = mutableSetOf<String>()
    private var shuffledOrder = emptyList<String>()

    fun played(videoId: String) {
        retryAfter.remove(videoId)
        seen.add(videoId)
        recent.remove(videoId)
        recent.addFirst(videoId)
        if (recent.size > 5) recent.removeLast()
        if (working.add(videoId)) {
            if (working.size > 128) working.remove(working.first())
            saveGood(working.toList())
        }
    }

    fun failed(videoId: String, code: Int = 150) {
        // A removed video or a disallowed embed won't be helped by repeated network requests.
        val blocked = code == 2 || code == 100 || code == 101 || code == 150
        retryAfter[videoId] = if (blocked) Long.MAX_VALUE else now() + 120_000L
        if (blocked && working.remove(videoId)) saveGood(working.toList())
    }

    fun playable(videoId: String?): String? {
        val until = retryAfter[videoId] ?: return videoId
        if (now() < until) return null
        retryAfter.remove(videoId)
        return videoId
    }

    fun forTitle(title: Title?): String? {
        title ?: return null
        val primary = playable(title.trailer)
        if (primary in working) return primary
        val backup = title.alternateTrailers.firstOrNull { it in working && playable(it) != null }
        return backup ?: primary ?: title.alternateTrailers.firstOrNull { playable(it) != null }
    }

    fun preview(title: Title?) = forTitle(title)?.takeUnless { it == stoppedPreview }

    fun resetCycle() {
        seen.clear()
        shuffledOrder = emptyList()
    }

    fun shown(title: Title) { preview(title)?.let(seen::add) }

    /** Choose without consuming a slot. Artwork prefetch, cueing and the timer must agree. */
    fun nextIndex(titles: List<Title>, current: Int, preferVideo: Boolean, only: Boolean = false): Int {
        if (titles.size <= 1) return 0
        val next = (current + 1) % titles.size
        if (!preferVideo) return next
        val currentVideo = forTitle(titles[current])
        val candidates = linkedMapOf<String, Int>()
        for (offset in 1 until titles.size) {
            val i = (current + offset) % titles.size
            val id = preview(titles[i]) ?: continue
            if (id != currentVideo) candidates.putIfAbsent(id, i)
        }
        if (candidates.isEmpty()) return if (only) current else next
        if (candidates.keys.all { it in seen }) {
            seen.clear()
            currentVideo?.let(seen::add)
            shuffledOrder = candidates.keys.shuffled(random)
        }
        // Keep a choice of trailers even in a small catalogue after the first pass.
        val avoid = recent.take((candidates.size + 1) / 2)
        val chosen = candidates.keys.filterNot { it in seen }.minWith(compareBy<String>(
            { it in avoid }, { shuffledOrder.indexOf(it) },
        ))
        return candidates.getValue(chosen)
    }

    /** D-pad browsing stays in catalogue order, even after automatic playback has shuffled. */
    fun browse(titles: List<Title>, current: Int, dir: Int, only: Boolean): Int {
        if (titles.size <= 1) return current
        for (step in 1 until titles.size) {
            val i = (current + dir * step).mod(titles.size)
            if (!only || preview(titles[i]) != null) return i
        }
        return current
    }
}
