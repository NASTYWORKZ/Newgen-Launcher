package com.newgen.launcher

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** One title from the Cinemeta catalogue. */
data class Title(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val background: String,
    val year: String,
    val rating: String,
    val description: String,
    val genres: List<String>,
    val trailer: String?,
    val logo: String? = null,
    val runtime: String = "",
) {
    val isSeries get() = type == "series"

    /** Nuvio-style first line: "Drama • Crime • 2024" */
    fun genreLine(): String = (genres.take(2) + listOfNotNull(year.ifBlank { null })).joinToString("  •  ")

    /** "1H 49M" from Cinemeta's "109 min"; blank if unknown. */
    fun runtimeLabel(): String {
        val m = Regex("""(\d+)\s*min""").find(runtime)?.groupValues?.get(1)?.toIntOrNull() ?: return ""
        return if (m >= 60) "${m / 60}H ${m % 60}M" else "${m}M"
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("type", type); put("name", name); put("poster", poster ?: "")
        put("background", background); put("year", year); put("rating", rating)
        put("description", description); put("genres", JSONArray(genres)); put("trailer", trailer ?: "")
        put("logo", logo ?: ""); put("runtime", runtime)
    }

    companion object {
        fun fromCache(o: JSONObject) = Title(
            id = o.getString("id"),
            type = o.optString("type"),
            name = o.optString("name"),
            poster = o.optString("poster").ifBlank { null },
            background = o.getString("background"),
            year = o.optString("year"),
            rating = o.optString("rating"),
            description = o.optString("description"),
            genres = o.optJSONArray("genres").strings(),
            trailer = o.optString("trailer").ifBlank { null },
            logo = o.optString("logo").ifBlank { null },
            runtime = o.optString("runtime"),
        )

        fun fromCinemeta(o: JSONObject, fallbackType: String): Title? {
            val id = o.optString("imdb_id").ifBlank { o.optString("id") }
            if (!id.startsWith("tt")) return null
            val name = o.optString("name").ifBlank { return null }
            val background = o.optString("background").ifBlank { return null }
            val genres = o.optJSONArray("genres").strings().ifEmpty { o.optJSONArray("genre").strings() }
            return Title(
                id = id,
                type = o.optString("type").ifBlank { fallbackType },
                name = name,
                poster = o.optString("poster").ifBlank { null },
                background = background,
                year = o.optString("releaseInfo").ifBlank { o.optString("year") }.trim(),
                rating = o.optString("imdbRating").trim(),
                description = o.optString("description").trim(),
                genres = genres,
                trailer = trailerOf(o),
                logo = o.optString("logo").ifBlank { null },
                runtime = o.optString("runtime").trim(),
            )
        }

        fun trailerOf(o: JSONObject): String? {
            o.optJSONArray("trailerStreams")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val yt = arr.optJSONObject(i)?.optString("ytId").orEmpty()
                    if (yt.isNotBlank()) return yt
                }
            }
            o.optJSONArray("trailers")?.let { arr ->
                var any: String? = null
                for (i in 0 until arr.length()) {
                    val t = arr.optJSONObject(i) ?: continue
                    val src = t.optString("source")
                    if (src.isBlank()) continue
                    if (t.optString("type").equals("Trailer", true)) return src
                    if (any == null) any = src
                }
                if (any != null) return any
            }
            return null
        }

        private fun JSONArray?.strings(): List<String> {
            if (this == null) return emptyList()
            return (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotBlank() } }
        }
    }
}

class ShowcaseRepository(context: Context) {
    private val dir = context.filesDir

    private fun cacheFile(s: ShowcaseSettings) = File(dir, "showcase_${s.cacheKey()}.json")

    suspend fun loadCache(s: ShowcaseSettings): List<Title> = withContext(Dispatchers.IO) {
        runCatching {
            val arr = JSONArray(cacheFile(s).readText())
            (0 until arr.length()).map { Title.fromCache(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    /** Fetches ~40 titles for the selection (movies and series interleaved when both) and caches them. */
    suspend fun fetch(s: ShowcaseSettings): List<Title> = withContext(Dispatchers.IO) {
        coroutineScope {
            val types = s.show.types
            val per = if (types.size == 2) 20 else 40
            val lists = types.map { type -> async { catalog(type, s).take(per) } }.awaitAll()
            val merged = ArrayList<Title>()
            for (i in 0 until (lists.maxOfOrNull { it.size } ?: 0)) {
                lists.forEach { l -> l.getOrNull(i)?.let(merged::add) }
            }
            val filled = merged.distinctBy { it.id }.map { t ->
                async { if (t.trailer != null) t else runCatching { withMetaTrailer(t) }.getOrDefault(t) }
            }.awaitAll()
            if (filled.isNotEmpty()) {
                runCatching { cacheFile(s).writeText(JSONArray(filled.map { it.toJson() }).toString()) }
            }
            filled
        }
    }

    private fun catalog(type: String, s: ShowcaseSettings): List<Title> {
        val urls = when (s.list) {
            // "New" = the year catalog; its required genre extra is the year. Fall back to last year early in January.
            ShowcaseSettings.ListKind.NEW -> {
                val y = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
                listOf("$BASE/catalog/$type/year/genre=$y.json", "$BASE/catalog/$type/year/genre=${y - 1}.json")
            }
            else -> {
                val id = s.list.catalogId
                val g = s.genre
                listOf(if (g == null) "$BASE/catalog/$type/$id.json"
                else "$BASE/catalog/$type/$id/genre=${java.net.URLEncoder.encode(g, "UTF-8").replace("+", "%20")}.json")
            }
        }
        for (url in urls) {
            val list = runCatching {
                val metas = JSONObject(get(url)).getJSONArray("metas")
                (0 until metas.length()).mapNotNull { Title.fromCinemeta(metas.getJSONObject(it), type) }
            }.getOrDefault(emptyList())
            if (list.size >= 5) return list
        }
        return emptyList()
    }

    private fun withMetaTrailer(t: Title): Title {
        val meta = JSONObject(get("$BASE/meta/${t.type}/${t.id}.json")).optJSONObject("meta") ?: return t
        return t.copy(trailer = Title.trailerOf(meta))
    }

    private fun get(url: String): String {
        var target = URL(url)
        repeat(5) {
            val c = target.openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("Accept", "application/json")
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location") ?: error("redirect without location")
                    target = URL(target, loc)
                    return@repeat
                }
                if (code != 200) error("HTTP $code for $target")
                return c.inputStream.bufferedReader().use { it.readText() }
            } finally {
                c.disconnect()
            }
        }
        error("too many redirects")
    }

    companion object {
        private const val BASE = "https://v3-cinemeta.strem.io"
    }
}
