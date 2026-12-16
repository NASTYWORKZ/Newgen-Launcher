package com.newgen.launcher

/** A user-stopped preview can be replayed. Failed videos stay hidden for this launcher session. */
internal class TrailerAvailability {
    var stoppedPreview: String? = null
    private val unavailable = mutableSetOf<String>()

    fun failed(videoId: String) {
        unavailable.add(videoId)
    }

    fun playable(videoId: String?): String? = videoId?.takeUnless { it in unavailable }
}
