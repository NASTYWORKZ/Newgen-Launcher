package com.newgen.launcher

import android.content.Context

/** Background showcase options, persisted in SharedPreferences. */
data class ShowcaseSettings(
    val show: Show = Show.ALL,
    val list: ListKind = ListKind.POPULAR,
    val genre: String? = null,
    val intervalSec: Int = 15,
    /** When music plays in ambient mode: show the music view (true) or keep the movie backdrop. */
    val musicView: Boolean = true,
    /** Autoplay trailers muted behind the UI. */
    val autoplayTrailers: Boolean = false,
    /** Autoplayed trailers play with sound instead of muted. */
    val autoplaySound: Boolean = false,
    val idleSec: Int = 30,
    val motion: Motion = Motion.NORMAL,
    val network: Boolean = false,
    val autoUpdates: Boolean = true,
    val playbackTime: Boolean = false,
    val trailersOnly: Boolean = false,
) {
    /** Only these fields decide which catalogue is fetched. */
    fun catalogKey() = Triple(show, list, effectiveGenre)

    enum class TrailerAction { HIDDEN, PLAY, UNMUTE, STOP }

    fun trailerAction(hasTrailer: Boolean, manual: Boolean, preview: Boolean, blocked: Boolean) = when {
        manual -> TrailerAction.STOP
        !hasTrailer -> TrailerAction.HIDDEN
        preview && !autoplaySound -> TrailerAction.UNMUTE
        !autoplayTrailers || !autoplaySound || blocked -> TrailerAction.PLAY
        else -> TrailerAction.HIDDEN
    }

    enum class Motion(val label: String, private val factor: Double) {
        FAST("Fast", 0.5), NORMAL("Normal", 1.0), SLOW("Slow", 1.5);
        fun duration(ms: Long) = (ms * factor).toLong()
    }

    enum class Show(val label: String, val types: List<String>) {
        ALL("Movies & TV", listOf("movie", "series")),
        MOVIES("Movies only", listOf("movie")),
        TV("TV only", listOf("series")),
    }

    /** Cinemeta catalog ids from https://v3-cinemeta.strem.io/manifest.json */
    enum class ListKind(val label: String, val catalogId: String) {
        POPULAR("Popular", "top"),
        NEW("New", "year"),
        TOP("Featured", "imdbRating"),
        ALLTIME("Top rated all time", ""),
    }

    /** Genre only applies to top/imdbRating (for "year" the genre extra is the year itself). */
    val genreApplies get() = list != ListKind.NEW

    val effectiveGenre get() = if (genreApplies) genre else null

    fun cacheKey() = "${show.name}_${list.name}_${(effectiveGenre ?: "any").replace(Regex("[^A-Za-z0-9]"), "")}"

    fun genreOptions(): List<String?> = listOf<String?>(null) + if (show == Show.MOVIES) MOVIE_GENRES else SERIES_GENRES

    fun save(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("show", show.name)
            .putString("list", list.name)
            .putString("genre", genre ?: "")
            .putInt("interval", intervalSec)
            .putBoolean("musicView", musicView)
            .putBoolean("autoplayTrailers", autoplayTrailers)
            .putBoolean("autoplaySound", autoplaySound)
            .putInt("idleSec", idleSec)
            .putString("motion", motion.name)
            .putBoolean("network", network)
            .putBoolean("autoUpdates", autoUpdates)
            .putBoolean("playbackTime", playbackTime)
            .putBoolean("trailersOnly", trailersOnly)
            .apply()
    }

    companion object {
        private const val PREFS = "showcase"
        val IDLE_TIMES = listOf(0, 15, 30, 60, 120, 300, 600)
        val INTERVALS = listOf(10, 15, 30, 60)

        // Genre options listed in the Cinemeta manifest (top / imdbRating catalogs).
        val MOVIE_GENRES = listOf(
            "Action", "Adventure", "Animation", "Biography", "Comedy", "Crime", "Documentary", "Drama",
            "Family", "Fantasy", "History", "Horror", "Mystery", "Romance", "Sci-Fi", "Sport", "Thriller",
            "War", "Western",
        )
        val SERIES_GENRES = MOVIE_GENRES + listOf("Reality-TV", "Talk-Show", "Game-Show")

        fun load(context: Context): ShowcaseSettings {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val s = ShowcaseSettings(
                show = runCatching { Show.valueOf(p.getString("show", "")!!) }.getOrDefault(Show.ALL),
                list = runCatching { ListKind.valueOf(p.getString("list", "")!!) }.getOrDefault(ListKind.POPULAR),
                genre = p.getString("genre", "")?.ifBlank { null },
                intervalSec = p.getInt("interval", 15).takeIf { it in INTERVALS } ?: 15,
                musicView = p.getBoolean("musicView", true),
                autoplayTrailers = p.getBoolean("autoplayTrailers", false),
                autoplaySound = p.getBoolean("autoplaySound", false),
                idleSec = p.getInt("idleSec", 30).takeIf { it in IDLE_TIMES } ?: 30,
                motion = Motion.entries.find { it.name == p.getString("motion", null) } ?: Motion.NORMAL,
                network = p.getBoolean("network", false),
                autoUpdates = p.getBoolean("autoUpdates", true),
                playbackTime = p.getBoolean("playbackTime", false),
                trailersOnly = p.getBoolean("trailersOnly", false),
            )
            return s.sanitized()
        }
    }

    /** Drops a genre that is not offered for the current Show value. */
    fun sanitized(): ShowcaseSettings = if (genre != null && genre !in genreOptions()) copy(genre = null) else this
}
