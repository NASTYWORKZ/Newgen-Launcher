package com.newgen.launcher

/** A user-stopped preview can be replayed. Failed videos stay hidden for this launcher session. */
internal class TrailerAvailability {
    var stoppedPreview: String? = null
    private val unavailable = mutableSetOf<String>()

    fun failed(videoId: String) {
        unavailable.add(videoId)
    }

    fun playable(videoId: String?): String? = videoId?.takeUnless { it in unavailable }

    fun forTitle(title: Title?): String? {
        title ?: return null
        return playable(title.trailer) ?: title.alternateTrailers.firstOrNull { it !in unavailable }
    }

    /** Only automatic fullscreen rotation prefers videos. The remote can still browse every title. */
    fun nextIndex(titles: List<Title>, current: Int, preferVideo: Boolean): Int {
        if (titles.size <= 1) return 0
        val next = (current + 1) % titles.size
        if (!preferVideo) return next
        val currentVideo = forTitle(titles[current])
        for (offset in 1 until titles.size) {
            val i = (current + offset) % titles.size
            val video = forTitle(titles[i]) ?: continue
            if (video != stoppedPreview && video != currentVideo) return i
        }
        return next
    }
}
