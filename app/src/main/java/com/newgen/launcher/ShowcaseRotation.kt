package com.newgen.launcher

/** Title deadlines use uptime. Animation scale and focus notifications never change the cadence. */
internal class ShowcaseRotation {
    enum class Mode { PAUSED, HOME, FULLSCREEN }

    var deadline: Long? = null
        private set
    private var remaining = 0L
    private var interval = 0L

    fun update(now: Long, intervalMs: Long, mode: Mode, restart: Boolean = false) {
        if (restart || interval != intervalMs) {
            interval = intervalMs
            remaining = intervalMs
            deadline = null
        }
        if (mode == Mode.PAUSED) {
            deadline?.let { remaining = (it - now).coerceAtLeast(0L) }
            deadline = null
        } else if (deadline == null) {
            deadline = now + remaining
        }
    }

    companion object {
        fun mode(
            visible: Boolean, fullscreen: Boolean, manual: Boolean, preview: Boolean, controlsFocused: Boolean,
            playbackTime: Boolean = false, waitingForVideo: Boolean = false,
        ): Mode = when {
            !visible || manual -> Mode.PAUSED
            fullscreen && playbackTime && waitingForVideo -> Mode.PAUSED
            fullscreen -> Mode.FULLSCREEN
            preview || controlsFocused -> Mode.PAUSED
            else -> Mode.HOME
        }
    }
}
