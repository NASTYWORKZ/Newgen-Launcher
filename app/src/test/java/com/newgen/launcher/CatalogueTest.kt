package com.newgen.launcher

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class CatalogueTest {
    @get:Rule
    val cache = TemporaryFolder()

    private val movies = ShowcaseSettings(show = ShowcaseSettings.Show.MOVIES)

    @Test fun metadataAlternatesSurviveCacheRefreshWithoutExtraRequests() = runBlocking {
        val requests = AtomicInteger()
        val meta = title("tt1", TRAILER)
        meta.getJSONArray("trailerStreams").put(JSONObject().put("ytId", "BBBBBBBBBBB"))
        val repository = ShowcaseRepository(cache.root, request = { url ->
            if ("/catalog/" in url) catalogue(title("tt1")) else {
                requests.incrementAndGet()
                metadata(meta)
            }
        })
        val first = repository.fetch(movies).single()
        assertEquals(listOf("BBBBBBBBBBB"), first.alternateTrailers)
        assertEquals(first, repository.loadCache(movies).single())
        assertEquals(first, repository.fetch(movies).single())
        assertEquals(1, requests.get())
    }

    @Test
    fun initialDeliveryWaitsForCallbackBeforeStartingTrailerLookups() = runBlocking {
        val enteredCallback = CompletableDeferred<List<Title>>()
        val releaseCallback = CompletableDeferred<Unit>()
        val metaRequests = AtomicInteger()
        val repository = ShowcaseRepository(cache.root, request = { url ->
            if ("/catalog/" in url) catalogue(title("tt1"), title("tt2", TRAILER))
            else {
                metaRequests.incrementAndGet()
                metadata(title("tt1", TRAILER))
            }
        })

        val fetch = async {
            repository.fetch(movies) { titles ->
                enteredCallback.complete(titles)
                releaseCallback.await()
            }
        }
        val initial = withTimeout(5_000) { enteredCallback.await() }
        assertEquals(listOf("tt1", "tt2"), initial.map { it.id })
        assertNull(initial.first().trailer)
        assertEquals(TRAILER, initial.last().trailer)
        assertEquals(0, metaRequests.get())

        releaseCallback.complete(Unit)
        val final = fetch.await()
        assertEquals(1, metaRequests.get())
        assertEquals(listOf(TRAILER, TRAILER), final.map { it.trailer })
        assertNull(initial.first().trailer)
        assertEquals(final, repository.loadCache(movies))
    }

    @Test
    fun yearFallbackOnlyRunsWhenCurrentYearHasNoUsableTitles() = runBlocking {
        val settings = movies.copy(list = ShowcaseSettings.ListKind.NEW)
        val requests = mutableListOf<String>()
        var current = catalogue(title("tt1", TRAILER))
        val repository = ShowcaseRepository(cache.root, request = { url ->
            requests += url
            if (requests.size == 1) current else catalogue(title("tt2", TRAILER))
        })

        assertEquals(listOf("tt1"), repository.fetch(settings).map { it.id })
        assertEquals(1, requests.size)

        requests.clear()
        current = catalogue(JSONObject().put("id", "tt9"))
        assertEquals(listOf("tt2"), repository.fetch(settings).map { it.id })
        val years = requests.map { it.substringAfter("/year/genre=").substringBefore(".json").toInt() }
        assertEquals(listOf(years.first(), years.first() - 1), years)
    }

    @Test
    fun trailerDeadlineKeepsCompletedLookupsAndCancelsOutstandingOnes() = runBlocking {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val cancelled = AtomicInteger()
        val repository = ShowcaseRepository(cache.root, request = { url ->
            when {
                "/catalog/" in url -> catalogue(*(1..9).map { title("tt$it") }.toTypedArray())
                url.endsWith("/tt1.json") -> metadata(title("tt1", TRAILER))
                else -> {
                    val count = active.incrementAndGet()
                    peak.updateAndGet { maxOf(it, count) }
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled.incrementAndGet()
                        active.decrementAndGet()
                    }
                }
            }
        }, trailerBudgetMs = 1_000)

        val final = withTimeout(5_000) { repository.fetch(movies) }
        assertEquals((1..9).map { "tt$it" }, final.map { it.id })
        assertEquals(TRAILER, final.first().trailer)
        assertTrue(final.drop(1).all { it.trailer == null })
        assertTrue(peak.get() in 1..6)
        assertTrue(cancelled.get() > 0)
        assertEquals(0, active.get())
        assertEquals(final, repository.loadCache(movies))
    }

    @Test
    fun cancellingAllTimeCancelsItsRequestsAndStopsTheNextBatch() = runBlocking {
        val started = AtomicInteger()
        val finished = AtomicInteger()
        val firstBatch = CompletableDeferred<Unit>()
        val settings = movies.copy(list = ShowcaseSettings.ListKind.ALLTIME, genre = "Drama")
        val repository = ShowcaseRepository(cache.root, request = {
            if (started.incrementAndGet() == 20) firstBatch.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                finished.incrementAndGet()
            }
        })

        val fetch = launch { repository.fetch(settings) { error("Cancelled batch delivered titles") } }
        withTimeout(5_000) {
            firstBatch.await()
            fetch.cancelAndJoin()
        }

        assertEquals(20, started.get())
        assertEquals(started.get(), finished.get())
        assertTrue(repository.loadCache(settings).isEmpty())
    }

    @Test
    fun cancellingDuringEnrichmentLeavesThePreviousCacheIntact() = runBlocking {
        val metaStarted = CompletableDeferred<Unit>()
        val metaFinished = CompletableDeferred<Unit>()
        val seed = ShowcaseRepository(cache.root, request = { catalogue(title("tt1", TRAILER)) })
        val cached = seed.fetch(movies)
        val repository = ShowcaseRepository(cache.root, request = { url ->
            if ("/catalog/" in url) catalogue(title("tt2"))
            else {
                metaStarted.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    metaFinished.complete(Unit)
                }
            }
        }, trailerBudgetMs = 30_000)

        val fetch = launch { repository.fetch(movies) { assertEquals("tt2", it.single().id) } }
        withTimeout(5_000) {
            metaStarted.await()
            fetch.cancelAndJoin()
        }
        assertTrue(metaFinished.isCompleted)
        assertEquals(cached, repository.loadCache(movies))
    }

    @Test
    fun lateFetchCannotOverwriteNewerCacheForTheSameSelection() = runBlocking {
        val requests = AtomicInteger()
        val oldInitial = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        val repository = ShowcaseRepository(cache.root, request = {
            catalogue(title("tt${requests.incrementAndGet()}", TRAILER))
        })

        val old = async {
            repository.fetch(movies) {
                oldInitial.complete(Unit)
                releaseOld.await()
            }
        }
        withTimeout(5_000) { oldInitial.await() }
        val fresh = repository.fetch(movies)
        releaseOld.complete(Unit)

        assertEquals("tt1", old.await().single().id)
        assertEquals("tt2", fresh.single().id)
        assertEquals(fresh, repository.loadCache(movies))
    }

    @Test
    fun offlineAndEmptyResponsesKeepCachedTitlesAndTrailers() = runBlocking {
        val offline = IOException("offline")
        val settings = movies.copy(genre = "Drama")
        var response: String? = catalogue(title("tt1", TRAILER))
        val repository = ShowcaseRepository(cache.root, request = { response ?: throw offline })
        val cached = repository.fetch(settings)

        response = null
        val failure = runCatching { repository.fetch(settings) { error("Offline fetch delivered titles") } }
        // Coroutine stack trace recovery can copy an exception across dispatchers.
        assertTrue(failure.exceptionOrNull() is IOException)
        assertEquals(offline.message, failure.exceptionOrNull()?.message)
        assertEquals(cached, repository.loadCache(settings))

        response = catalogue()
        assertTrue(repository.fetch(settings) { error("Empty fetch delivered titles") }.isEmpty())
        assertEquals(cached, repository.loadCache(settings))

        response = catalogue(title("tt1"))
        val refreshed = repository.fetch(settings) { assertEquals(TRAILER, it.single().trailer) }
        assertEquals(cached, refreshed)
    }

    private fun title(id: String, trailer: String? = null): JSONObject = JSONObject()
        .put("id", id)
        .put("name", id)
        .put("background", "background/$id")
        .apply {
            if (trailer != null) put("trailerStreams", JSONArray().put(JSONObject().put("ytId", trailer)))
        }

    private fun catalogue(vararg titles: JSONObject): String = JSONObject().put("metas", JSONArray(titles.toList())).toString()

    private fun metadata(title: JSONObject): String = JSONObject().put("meta", title).toString()

    companion object {
        private const val TRAILER = "abcdefghijk"
    }
}
