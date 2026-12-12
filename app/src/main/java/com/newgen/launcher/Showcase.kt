package com.newgen.launcher

import android.content.Context
import android.util.Log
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
        put("id", id); put("type", type); put("name", name)
        put("background", background); put("year", year); put("rating", rating)
        put("description", description); put("genres", JSONArray(genres)); put("trailer", trailer ?: "")
        put("logo", logo ?: ""); put("runtime", runtime)
    }

    companion object {
        fun fromCache(o: JSONObject) = Title(
            id = o.getString("id"),
            type = o.optString("type"),
            name = o.optString("name"),
            background = o.getString("background"),
            year = o.optString("year"),
            rating = o.optString("rating"),
            description = o.optString("description"),
            genres = o.optJSONArray("genres").strings(),
            trailer = o.optString("trailer").takeIf(YT_ID::matches),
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
                    if (YT_ID.matches(yt)) return yt
                }
            }
            o.optJSONArray("trailers")?.let { arr ->
                var any: String? = null
                for (i in 0 until arr.length()) {
                    val t = arr.optJSONObject(i) ?: continue
                    val src = t.optString("source")
                    if (!YT_ID.matches(src)) continue
                    if (t.optString("type").equals("Trailer", true)) return src
                    if (any == null) any = src
                }
                if (any != null) return any
            }
            return null
        }

        /** A YouTube video id. Anything else from the catalogue is dropped: the id is written into the player page. */
        private val YT_ID = Regex("[A-Za-z0-9_-]{11}")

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

    /**
     * Fetches ~40 titles for the selection (movies and series interleaved when both) and caches them.
     * Throws when every catalogue request failed (offline); an empty list means nothing matched.
     */
    suspend fun fetch(s: ShowcaseSettings): List<Title> = withContext(Dispatchers.IO) {
        coroutineScope {
            val types = s.show.types
            val per = if (types.size == 2) 20 else 40
            val results = types.map { type -> async { runCatching { catalog(type, s).take(per) } } }.awaitAll()
            if (results.isNotEmpty() && results.all { it.isFailure }) throw results.first().exceptionOrNull()!!
            val lists = results.mapNotNull { it.getOrNull() }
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
            ShowcaseSettings.ListKind.ALLTIME -> return allTime(type, s.genre)
            else -> {
                val id = s.list.catalogId
                val g = s.genre
                listOf(if (g == null) "$BASE/catalog/$type/$id.json"
                else "$BASE/catalog/$type/$id/genre=${java.net.URLEncoder.encode(g, "UTF-8").replace("+", "%20")}.json")
            }
        }
        var error: Throwable? = null
        var anyOk = false
        for (url in urls) {
            val list = runCatching {
                val metas = JSONObject(get(url)).getJSONArray("metas")
                (0 until metas.length()).mapNotNull { Title.fromCinemeta(metas.getJSONObject(it), type) }
            }.onFailure { Log.w("NewGen", "Catalogue fetch failed: $url", it); error = it }
                .onSuccess { anyOk = true }.getOrDefault(emptyList())
            if (list.size >= 5) return list
        }
        // Every request failed: let the caller tell "offline" from "nothing found".
        if (!anyOk) error?.let { throw it }
        return emptyList()
    }

    /** Curated all-time greats (IMDb ids, checked against Cinemeta); a fresh random pick each fetch. */
    private fun allTime(type: String, genre: String?): List<Title> {
        val ids = (if (type == "movie") ALLTIME_MOVIES else ALLTIME_SERIES).trim().split(" ").shuffled()
        val out = ArrayList<Title>()
        var error: Throwable? = null
        var anyOk = false
        // One request per title, so fetch in batches and stop at 40: with a genre only some titles match.
        for (batch in ids.chunked(20)) {
            val results = batch.parallelStream().map { id ->
                runCatching {
                    JSONObject(get("$BASE/meta/$type/$id.json")).optJSONObject("meta")?.let { Title.fromCinemeta(it, type) }
                }.onFailure { Log.w("NewGen", "Title fetch failed: $id", it) }
            }.collect(java.util.stream.Collectors.toList())
            for (r in results) if (r.isSuccess) anyOk = true else error = r.exceptionOrNull()
            out += results.mapNotNull { it.getOrNull() }
                .filter { genre == null || it.genres.any { g -> g.equals(genre, ignoreCase = true) } }
            if (out.size >= 40) break
        }
        // Every title failed: let the caller tell "offline" from "nothing found". Partial failures keep what worked.
        if (!anyOk) error?.let { throw it }
        return out
    }

    private val ALLTIME_MOVIES = "tt0047478 tt0050083 tt0060196 tt0062622 tt0066921 tt0068646 tt0070735 tt0071562 tt0073486 tt0075314 tt0076759 tt0078748 tt0078788 tt0080684 tt0081505 tt0082971 tt0086190 tt0086250 tt0086879 tt0088763 tt0090605 tt0093058 tt0095327 tt0099685 tt0102926 tt0103064 tt0105236 tt0108052 tt0109830 tt0110357 tt0110413 tt0110912 tt0111161 tt0112573 tt0114369 tt0114709 tt0114814 tt0118799 tt0119217 tt0119698 tt0120689 tt0120737 tt0120815 tt0133093 tt0137523 tt0167260 tt0167261 tt0169547 tt0172495 tt0208092 tt0209144 tt0211915 tt0245429 tt0253474 tt0264464 tt0317248 tt0338013 tt0361748 tt0372784 tt0405094 tt0407887 tt0434409 tt0468569 tt0482571 tt0816692 tt0910970 tt0993846 tt1130884 tt1345836 tt1375666 tt1392190 tt15239678 tt15398776 tt1853728 tt2582802 tt4154756 tt4154796 tt4633694 tt6751668 tt7286456"
    private val ALLTIME_SERIES = "tt0081846 tt0096697 tt0098904 tt0098936 tt0106179 tt0108778 tt0118421 tt0121955 tt0141842 tt0185906 tt0303461 tt0306414 tt0348914 tt0367279 tt0374463 tt0386676 tt0407362 tt0411008 tt0412142 tt0417299 tt0460649 tt0472954 tt0475784 tt0773262 tt0795176 tt0804503 tt0877057 tt0903747 tt0944947 tt10048342 tt11126994 tt11280740 tt1190634 tt1266020 tt1355642 tt1439629 tt1474684 tt1475582 tt1520211 tt1586680 tt1632701 tt1856010 tt1870479 tt2085059 tt2306299 tt2356777 tt2395695 tt2401256 tt2442560 tt2560140 tt2707408 tt2802850 tt2861424 tt3032476 tt3581920 tt4574334 tt4786824 tt5071412 tt5290382 tt5491994 tt5753856 tt7366338 tt7660850 tt8111088 tt8420184 tt9253284"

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
