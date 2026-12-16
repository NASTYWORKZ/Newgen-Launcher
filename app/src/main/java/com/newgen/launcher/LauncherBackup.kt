package com.newgen.launcher

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.ByteArrayOutputStream

/** Only portable preferences, never permissions, filesystem paths or arbitrary preference keys. */
data class LauncherBackup(val settings: ShowcaseSettings, val favourites: List<String>, val hidden: Set<String>) {
    fun encode(): String = JSONObject().apply {
        put("format", "newgen-1")
        put("show", settings.show.name)
        put("list", settings.list.name)
        put("genre", settings.genre.orEmpty())
        put("interval", settings.intervalSec)
        put("music", settings.musicView)
        put("autoplay", settings.autoplayTrailers)
        put("sound", settings.autoplaySound)
        put("idle", settings.idleSec)
        put("motion", settings.motion.name)
        put("network", settings.network)
        put("autoUpdates", settings.autoUpdates)
        put("playbackTime", settings.playbackTime)
        put("trailersOnly", settings.trailersOnly)
        put("favourites", JSONArray(favourites))
        put("hidden", JSONArray(hidden.toList()))
    }.toString(2)

    companion object {
        fun read(input: InputStream): LauncherBackup {
            val data = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                require(data.size() + n <= 512 * 1024)
                data.write(buf, 0, n)
            }
            val json = JSONObject(data.toString("UTF-8"))
            require(json.get("format") == "newgen-1")
            fun packages(key: String): List<String> {
                val array = json.getJSONArray(key)
                val pkg = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)*")
                return List(array.length()) { i ->
                    (array.get(i) as String).also { require(it.length <= 255 && pkg.matches(it)) }
                }.distinct()
            }
            val settings = ShowcaseSettings(
                show = ShowcaseSettings.Show.valueOf(json.get("show") as String),
                list = ShowcaseSettings.ListKind.valueOf(json.get("list") as String),
                genre = (json.get("genre") as String).ifEmpty { null },
                intervalSec = json.get("interval") as Int,
                musicView = json.get("music") as Boolean,
                autoplayTrailers = json.get("autoplay") as Boolean,
                autoplaySound = json.get("sound") as Boolean,
                idleSec = json.get("idle") as Int,
                motion = ShowcaseSettings.Motion.valueOf(json.get("motion") as String),
                network = json.get("network") as Boolean,
                autoUpdates = if (json.has("autoUpdates")) json.get("autoUpdates") as Boolean else true,
                playbackTime = if (json.has("playbackTime")) json.get("playbackTime") as Boolean else false,
                trailersOnly = if (json.has("trailersOnly")) json.get("trailersOnly") as Boolean else false,
            )
            require(settings.intervalSec in ShowcaseSettings.INTERVALS &&
                settings.idleSec in ShowcaseSettings.IDLE_TIMES && settings == settings.sanitized())
            return LauncherBackup(settings, packages("favourites"), packages("hidden").toSet())
        }
    }
}
