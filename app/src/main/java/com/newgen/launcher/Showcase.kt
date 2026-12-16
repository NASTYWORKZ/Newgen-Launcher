package com.newgen.launcher

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.coroutines.resumeWithException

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
    val alternateTrailers: List<String> = emptyList(),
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
        put("alternateTrailers", JSONArray(alternateTrailers))
    }

    companion object {
        fun fromCache(o: JSONObject): Title {
            val trailer = o.optString("trailer").takeIf(YT_ID::matches)
            val alternates = o.optJSONArray("alternateTrailers").strings()
                .filter { it != trailer && YT_ID.matches(it) }.distinct().take(2)
            return Title(
                id = o.getString("id"),
                type = o.optString("type"),
                name = o.optString("name"),
                background = o.getString("background"),
                year = o.optString("year"),
                rating = o.optString("rating"),
                description = o.optString("description"),
                genres = o.optJSONArray("genres").strings(),
                trailer = trailer,
                logo = o.optString("logo").ifBlank { null },
                runtime = o.optString("runtime"),
                alternateTrailers = alternates,
            )
        }

        fun fromCinemeta(o: JSONObject, fallbackType: String): Title? {
            val id = o.optString("imdb_id").ifBlank { o.optString("id") }
            if (!id.startsWith("tt")) return null
            val name = o.optString("name").ifBlank { return null }
            val background = o.optString("background").ifBlank { return null }
            val genres = o.optJSONArray("genres").strings().ifEmpty { o.optJSONArray("genre").strings() }
            val videos = trailerIds(o)
            return Title(
                id = id,
                type = o.optString("type").ifBlank { fallbackType },
                name = name,
                background = background,
                year = o.optString("releaseInfo").ifBlank { o.optString("year") }.trim(),
                rating = o.optString("imdbRating").trim(),
                description = o.optString("description").trim(),
                genres = genres,
                trailer = videos.firstOrNull(),
                logo = o.optString("logo").ifBlank { null },
                runtime = o.optString("runtime").trim(),
                alternateTrailers = videos.drop(1),
            )
        }

        fun trailerOf(o: JSONObject): String? = trailerIds(o).firstOrNull()

        /** Preserve the primary selection. Only trailer streams and actual trailers can be backups. */
        internal fun trailerIds(o: JSONObject): List<String> {
            val ids = linkedSetOf<String>()
            val streams = o.optJSONArray("trailerStreams")
            for (i in 0 until (streams?.length() ?: 0)) {
                val stream = streams?.optJSONObject(i) ?: continue
                val id = stream.optString("ytId")
                val type = stream.optString("type")
                if (YT_ID.matches(id) && (ids.isEmpty() || type.isBlank() || type.equals("Trailer", true))) ids += id
                if (ids.size == 3) return ids.toList()
            }
            val trailers = o.optJSONArray("trailers")
            var fallback: String? = null
            for (i in 0 until (trailers?.length() ?: 0)) {
                val item = trailers?.optJSONObject(i) ?: continue
                val id = item.optString("source")
                if (!YT_ID.matches(id)) continue
                if (fallback == null) fallback = id
                if (item.optString("type").equals("Trailer", true)) ids += id
                if (ids.size == 3) break
            }
            return if (ids.isEmpty()) listOfNotNull(fallback) else ids.toList()
        }

        /** A YouTube video id. Anything else from the catalogue is dropped: the id is written into the player page. */
        private val YT_ID = Regex("[A-Za-z0-9_-]{11}")

        private fun JSONArray?.strings(): List<String> {
            if (this == null) return emptyList()
            return (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotBlank() } }
        }
    }
}

class ShowcaseRepository internal constructor(
    private val dir: File,
    private val request: suspend (String) -> String = { url -> getCinemeta(url) },
    private val trailerBudgetMs: Long = 5_000,
) {
    constructor(context: Context) : this(context.filesDir)

    private val latestFetchByCache = mutableMapOf<File, Any>()

    private fun cacheFile(s: ShowcaseSettings) = File(dir, "showcase_${s.cacheKey()}.json")

    suspend fun loadCache(s: ShowcaseSettings): List<Title> = withContext(Dispatchers.IO) {
        readCache(cacheFile(s))
    }

    /**
     * Delivers non-empty catalogue results on the caller's context before looking up missing trailers.
     * Returns and caches the result with any trailers found within the enrichment budget.
     * Throws when every catalogue request failed (offline); an empty list means nothing matched.
     */
    suspend fun fetch(s: ShowcaseSettings, onInitial: suspend (List<Title>) -> Unit = {}): List<Title> {
        currentCoroutineContext().ensureActive()
        val cache = cacheFile(s)
        val token = Any()
        synchronized(latestFetchByCache) { latestFetchByCache[cache] = token }
        try {
            val initial = withContext(Dispatchers.IO) {
                val titles = fetchInitial(s)
                if (titles.none { it.trailer == null }) return@withContext titles
                val cached = readCache(cache).associateBy { it.type to it.id }
                titles.map { title ->
                    val previous = cached[title.type to title.id]
                    if (title.trailer == null && previous?.trailer != null) {
                        title.copy(trailer = previous.trailer, alternateTrailers = previous.alternateTrailers)
                    } else title
                }
            }
            if (initial.isEmpty()) return initial
            onInitial(initial)
            return withContext(Dispatchers.IO) {
                // All-time titles already came from the full metadata endpoint.
                val filled = if (s.list == ShowcaseSettings.ListKind.ALLTIME) initial else enrich(initial)
                writeCache(cache, token, filled)
                filled
            }
        } finally {
            synchronized(latestFetchByCache) {
                if (latestFetchByCache[cache] === token) latestFetchByCache.remove(cache)
            }
        }
    }

    private fun readCache(cache: File): List<Title> = runCatching {
        val arr = JSONArray(cache.readText())
        (0 until arr.length()).map { Title.fromCache(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private suspend fun writeCache(cache: File, token: Any, titles: List<Title>) {
        val context = currentCoroutineContext()
        context.ensureActive()
        try {
            val temp = File.createTempFile(cache.name, ".tmp", dir)
            try {
                temp.writeText(JSONArray(titles.map { it.toJson() }).toString())
                synchronized(latestFetchByCache) {
                    context.ensureActive()
                    if (latestFetchByCache[cache] === token) {
                        Files.move(temp.toPath(), cache.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    }
                }
            } finally {
                temp.delete()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A cache I/O failure should not discard a successful fetch.
            context.ensureActive()
        }
    }

    private suspend fun fetchInitial(s: ShowcaseSettings): List<Title> = coroutineScope {
        val types = s.show.types
        val per = if (types.size == 2) 20 else 40
        val results = types.map { type -> async { attempt { catalog(type, s, per).take(per) } } }.awaitAll()
        if (results.all { it.isFailure }) throw results.first().exceptionOrNull()!!
        val lists = results.mapNotNull { it.getOrNull() }
        val merged = ArrayList<Title>()
        for (i in 0 until (lists.maxOfOrNull { it.size } ?: 0)) {
            lists.forEach { list -> list.getOrNull(i)?.let(merged::add) }
        }
        merged.distinctBy { it.id }
    }

    private suspend fun enrich(titles: List<Title>): List<Title> {
        val missing = titles.indices.filter { titles[it].trailer == null }
        if (missing.isEmpty()) return titles
        val filled = titles.toTypedArray()
        val permits = Semaphore(6)
        withTimeoutOrNull(trailerBudgetMs) {
            for (index in missing) launch {
                permits.withPermit {
                    val title = titles[index]
                    filled[index] = attempt { withMetaTrailer(title) }.getOrDefault(title)
                }
            }
        }
        return filled.toList()
    }

    private suspend fun catalog(type: String, s: ShowcaseSettings, limit: Int): List<Title> {
        val urls = when (s.list) {
            // "New" = the year catalog; its required genre extra is the year. Fall back to last year early in January.
            ShowcaseSettings.ListKind.NEW -> {
                val y = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
                listOf("$BASE/catalog/$type/year/genre=$y.json", "$BASE/catalog/$type/year/genre=${y - 1}.json")
            }
            ShowcaseSettings.ListKind.ALLTIME -> return allTime(type, s.genre, limit)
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
            val result = attempt("Catalogue fetch failed: $url") {
                val metas = JSONObject(request(url)).getJSONArray("metas")
                (0 until metas.length()).mapNotNull { Title.fromCinemeta(metas.getJSONObject(it), type) }
            }
            result.exceptionOrNull()?.let { error = it }
            val titles = result.getOrNull() ?: continue
            anyOk = true
            if (titles.isNotEmpty()) return titles
        }
        // Every request failed: let the caller tell "offline" from "nothing found".
        if (!anyOk) error?.let { throw it }
        return emptyList()
    }

    /** Curated all-time greats (IMDb ids, checked against Cinemeta); a fresh random pick each fetch. */
    private suspend fun allTime(type: String, genre: String?, limit: Int): List<Title> {
        val ids = (if (type == "movie") ALLTIME_MOVIES else ALLTIME_SERIES).trim().split(" ").shuffled()
        val out = ArrayList<Title>()
        var error: Throwable? = null
        var anyOk = false
        // With a genre, only some titles will match. Stop once the selection has enough titles.
        for (batch in ids.chunked(20)) {
            currentCoroutineContext().ensureActive()
            val results = coroutineScope {
                batch.map { id ->
                    async { attempt("Title fetch failed: $id") { metadata(type, id)?.let { Title.fromCinemeta(it, type) } } }
                }.awaitAll()
            }
            for (r in results) if (r.isSuccess) anyOk = true else error = r.exceptionOrNull()
            out += results.mapNotNull { it.getOrNull() }
                .filter { genre == null || it.genres.any { g -> g.equals(genre, ignoreCase = true) } }
            if (out.size >= limit) break
        }
        // Every title failed: let the caller tell "offline" from "nothing found". Partial failures keep what worked.
        if (!anyOk) error?.let { throw it }
        return out
    }

    private val ALLTIME_MOVIES = "tt0047478 tt0050083 tt0060196 tt0062622 tt0066921 tt0068646 tt0070735 tt0071562 tt0073486 tt0075314 tt0076759 tt0078748 tt0078788 tt0080684 tt0081505 tt0082971 tt0086190 tt0086250 tt0086879 tt0088763 tt0090605 tt0093058 tt0095327 tt0099685 tt0102926 tt0103064 tt0105236 tt0108052 tt0109830 tt0110357 tt0110413 tt0110912 tt0111161 tt0112573 tt0114369 tt0114709 tt0114814 tt0118799 tt0119217 tt0119698 tt0120689 tt0120737 tt0120815 tt0133093 tt0137523 tt0167260 tt0167261 tt0169547 tt0172495 tt0208092 tt0209144 tt0211915 tt0245429 tt0253474 tt0264464 tt0317248 tt0338013 tt0361748 tt0372784 tt0405094 tt0407887 tt0434409 tt0468569 tt0482571 tt0816692 tt0910970 tt0993846 tt1130884 tt1345836 tt1375666 tt1392190 tt15239678 tt15398776 tt1853728 tt2582802 tt4154756 tt4154796 tt4633694 tt6751668 tt7286456"
    private val ALLTIME_SERIES = "tt0081846 tt0096697 tt0098904 tt0098936 tt0106179 tt0108778 tt0118421 tt0121955 tt0141842 tt0185906 tt0303461 tt0306414 tt0348914 tt0367279 tt0374463 tt0386676 tt0407362 tt0411008 tt0412142 tt0417299 tt0460649 tt0472954 tt0475784 tt0773262 tt0795176 tt0804503 tt0877057 tt0903747 tt0944947 tt10048342 tt11126994 tt11280740 tt1190634 tt1266020 tt1355642 tt1439629 tt1474684 tt1475582 tt1520211 tt1586680 tt1632701 tt1856010 tt1870479 tt2085059 tt2306299 tt2356777 tt2395695 tt2401256 tt2442560 tt2560140 tt2707408 tt2802850 tt2861424 tt3032476 tt3581920 tt4574334 tt4786824 tt5071412 tt5290382 tt5491994 tt5753856 tt7366338 tt7660850 tt8111088 tt8420184 tt9253284"

    private suspend fun metadata(type: String, id: String): JSONObject? =
        JSONObject(request("$BASE/meta/$type/$id.json")).optJSONObject("meta")

    private suspend fun withMetaTrailer(t: Title): Title {
        val meta = metadata(t.type, t.id) ?: return t
        val videos = Title.trailerIds(meta)
        return t.copy(trailer = videos.firstOrNull(), alternateTrailers = videos.drop(1))
    }

    private suspend fun <T> attempt(message: String? = null, block: suspend () -> T): Result<T> {
        currentCoroutineContext().ensureActive()
        return try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            if (message != null) logger.log(Level.WARNING, message, e)
            Result.failure(e)
        }
    }

    companion object {
        private const val BASE = "https://v3-cinemeta.strem.io"
        private val logger = Logger.getLogger("NewGen")
        private val client by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
        }

        private suspend fun getCinemeta(url: String): String = suspendCancellableCoroutine { continuation ->
            val call = client.newCall(Request.Builder().url(url).header("Accept", "application/json").build())
            continuation.invokeOnCancellation { call.cancel() }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            if (it.code != 200) throw IOException("HTTP ${it.code} for $url")
                            it.body?.string() ?: throw IOException("Empty response for $url")
                        }
                    })
                }
            })
        }
    }
}
