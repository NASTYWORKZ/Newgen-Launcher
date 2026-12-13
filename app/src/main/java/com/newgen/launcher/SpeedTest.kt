package com.newgen.launcher

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import java.io.IOException
import java.util.concurrent.TimeUnit.MILLISECONDS
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

/** Cloudflare speed test: ping, then download, then upload. */
object SpeedTest {
    enum class Stage { PING, DOWN, UP }
    data class Result(val pingMs: Int, val downMbps: Double, val upMbps: Double)

    private const val BASE = "https://speed.cloudflare.com"
    private const val TIMEOUT_MS = 5_000L
    private const val PINGS = 5
    private const val WORKERS = 4
    private const val CHUNK = 64 * 1024
    private const val DOWN_BYTES = 25_000_000
    private const val UP_BYTES = 25_000_000
    private const val TICK_MS = 250L
    private const val WARMUP_NS = 1_000_000_000L
    private const val STALL_NS = 2_000_000_000L
    private const val DURATION_NS = 7_000_000_000L

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_MS, MILLISECONDS)
            .readTimeout(TIMEOUT_MS, MILLISECONDS)
            .writeTimeout(TIMEOUT_MS, MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }
    private val cleanup = CoroutineScope(Dispatchers.IO)
    private val pingRequest = Request.Builder().url("$BASE/__down?bytes=0").build()
    private val downRequest = Request.Builder().url("$BASE/__down?bytes=$DOWN_BYTES").build()
    private val uploadType = "application/octet-stream".toMediaType()

    /** Reports on the caller's context. Throws IOException when a stage fails. */
    suspend fun run(report: (Stage, Double) -> Unit): Result {
        currentCoroutineContext().ensureActive()
        report(Stage.PING, 0.0)
        val pingMs = ping()
        val down = transfer(Stage.DOWN, report, ::download)
        val up = transfer(Stage.UP, report, ::upload)
        return Result(pingMs, down, up)
    }

    /** Drop the first successful ping when possible to exclude the TLS handshake. */
    private suspend fun ping(): Int {
        val times = mutableListOf<Long>()
        repeat(PINGS) {
            currentCoroutineContext().ensureActive()
            val start = System.nanoTime()
            val call = client.newCall(pingRequest)
            call.timeout().timeout(TIMEOUT_MS, MILLISECONDS)
            try {
                times += readResponse(call) { response ->
                    response.requireOk()
                    response.body?.source()?.skipAll()
                    System.nanoTime() - start
                }
            } catch (_: IOException) {
                // Skip failed samples.
            }
        }
        val best = times.drop(1).ifEmpty { times }.minOrNull() ?: throw IOException("no ping")
        return (best / 1_000_000.0).roundToInt()
    }

    private suspend fun transfer(
        stage: Stage,
        report: (Stage, Double) -> Unit,
        worker: suspend (TransferWindow) -> Unit,
    ): Double = coroutineScope {
        report(stage, 0.0)
        val window = TransferWindow()
        val workers = List(WORKERS) {
            launch(Dispatchers.Default) {
                try {
                    while (window.hasTime()) {
                        ensureActive()
                        worker(window)
                    }
                } catch (_: IOException) {
                    // Other workers can keep measuring when one connection fails.
                } finally {
                    window.workerFinished()
                }
            }
        }
        try {
            var sample = window.sample()
            while (!sample.done) {
                delay(TICK_MS)
                sample = window.sample()
                sample.mbps?.let { report(stage, it) }
            }
            checkNotNull(sample.mbps)
        } finally {
            window.stop()
            workers.forEach { it.cancel() }
        }
    }

    private suspend fun download(window: TransferWindow) {
        readResponse(transferCall(downRequest, window)) { response ->
            response.requireOk()
            val source = response.body?.source() ?: throw IOException("empty download response")
            val buffer = ByteArray(CHUNK)
            while (window.hasTime()) {
                val count = source.read(buffer)
                if (count < 0) break
                window.record(count)
            }
        }
    }

    private suspend fun upload(window: TransferWindow) {
        val body = object : RequestBody() {
            override fun contentType() = uploadType
            override fun contentLength() = UP_BYTES.toLong()
            override fun isOneShot() = true

            override fun writeTo(sink: BufferedSink) {
                val buffer = ByteArray(CHUNK)
                var remaining = UP_BYTES
                while (remaining > 0) {
                    if (!window.hasTime()) throw IOException("upload deadline exceeded")
                    val count = minOf(buffer.size, remaining)
                    sink.write(buffer, 0, count)
                    sink.emit()
                    window.record(count)
                    remaining -= count
                }
            }
        }
        val request = Request.Builder().url("$BASE/__up").post(body).build()
        readResponse(transferCall(request, window)) { it.requireOk() }
    }

    private fun transferCall(request: Request, window: TransferWindow): Call =
        client.newCall(request).also { it.timeout().deadlineNanoTime(window.deadline) }

    private fun Response.requireOk() {
        if (code != 200) throw IOException("HTTP $code")
    }

    private fun BufferedSource.skipAll() {
        val buffer = Buffer()
        while (read(buffer, CHUNK.toLong()) >= 0) buffer.clear()
    }

    internal suspend fun <T> readResponse(call: Call, read: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            // Cancellation can run on Main. Socket shutdown belongs on IO, and the
            // cancelled coroutine can return even if the HTTP callback is still unwinding.
            continuation.invokeOnCancellation { cleanup.launch { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isActive) {
                        continuation.resumeWith(runCatching { response.use(read) })
                    } else {
                        response.close()
                    }
                }
            })
        }

    internal class TransferWindow(private val clock: () -> Long = System::nanoTime) {
        private val start = clock()
        val deadline = start + DURATION_NS
        @Volatile private var stopped = false
        private var measuredBytes = 0L
        private var lastProgress = WARMUP_NS
        private var stalled = false
        private var failedWorkers = 0

        internal data class Sample(val mbps: Double?, val done: Boolean)

        fun hasTime(): Boolean = !stopped && deadline - clock() > 0

        fun stop() {
            stopped = true
        }

        @Synchronized
        fun record(count: Int) {
            val elapsed = clock() - start
            if (stopped || count <= 0 || elapsed < WARMUP_NS || elapsed >= DURATION_NS) return
            stalled = stalled || elapsed - lastProgress >= STALL_NS
            measuredBytes += count
            lastProgress = elapsed
        }

        @Synchronized
        fun workerFinished() {
            if (hasTime()) failedWorkers++
        }

        @Synchronized
        fun sample(): Sample {
            val elapsed = minOf(clock() - start, DURATION_NS)
            if (failedWorkers == WORKERS) throw IOException("connection lost")
            val done = elapsed == DURATION_NS
            if (done && measuredBytes == 0L) throw IOException("no data after warm-up")
            if (stalled || elapsed - lastProgress >= STALL_NS) throw IOException("transfer stalled")
            val measuredNs = elapsed - WARMUP_NS
            val mbps = if (measuredNs > 0) measuredBytes * 8_000.0 / measuredNs else null
            return Sample(mbps, done)
        }
    }
}
