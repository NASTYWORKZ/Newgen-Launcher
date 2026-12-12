package com.newgen.launcher

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/** Cloudflare speed test over HttpURLConnection: ping, then download, then upload. */
object SpeedTest {
    enum class Stage { PING, DOWN, UP }
    data class Result(val pingMs: Int, val downMbps: Double, val upMbps: Double)

    private const val BASE = "https://speed.cloudflare.com"
    private const val TIMEOUT_MS = 5_000
    private const val PINGS = 5
    private const val WORKERS = 4
    private const val CHUNK = 64 * 1024
    private const val DOWN_BYTES = 25_000_000
    private const val UP_BYTES = 25_000_000
    private const val TICK_MS = 250L
    private const val WARMUP_NS = 1_000_000_000L
    private const val DEADLINE_NS = 7_000_000_000L

    /** Call from the main thread. `report` is invoked on the caller's context with live Mbps (0.0 for PING). Throws IOException if nothing could be transferred. */
    suspend fun run(report: (Stage, Double) -> Unit): Result {
        report(Stage.PING, 0.0)
        val pingMs = ping()
        val down = transfer(Stage.DOWN, report) { counter, deadline, conns -> downloadWorker(counter, deadline, conns) }
        val up = transfer(Stage.UP, report) { counter, deadline, conns -> uploadWorker(counter, deadline, conns) }
        return Result(pingMs, down, up)
    }

    /** Five sequential GETs; the first (carries the TLS handshake) is dropped and the fastest of the rest wins. */
    private suspend fun ping(): Int = withContext(Dispatchers.IO) {
        val times = mutableListOf<Long>()
        repeat(PINGS) {
            ensureActive()
            val t0 = System.nanoTime()
            var c: HttpURLConnection? = null
            try {
                c = URL("$BASE/__down?bytes=0").openConnection() as HttpURLConnection
                c.connectTimeout = TIMEOUT_MS
                c.readTimeout = TIMEOUT_MS
                if (c.responseCode == 200) {
                    c.inputStream.use { it.readBytes() }
                    times += System.nanoTime() - t0
                } else {
                    c.disconnect()
                }
            } catch (e: IOException) {
                // a failed sample is skipped
                c?.disconnect()
            }
        }
        val best = times.drop(1).ifEmpty { times }.minOrNull() ?: throw IOException("no ping")
        (best / 1_000_000.0).roundToInt()
    }

    /** Four workers move bytes; the first second is warm-up, then live Mbps every 250 ms until the 7 s deadline. */
    private suspend fun transfer(
        stage: Stage,
        report: (Stage, Double) -> Unit,
        worker: CoroutineScope.(AtomicLong, Long, MutableSet<HttpURLConnection>) -> Unit,
    ): Double {
        report(stage, 0.0)
        val bytes = AtomicLong(0)
        val start = System.nanoTime()
        val deadline = start + DEADLINE_NS
        // Open connections, closed from here when time is up or the test is cancelled:
        // a worker blocked in a read or write (a stalled upload has no timeout) has no other way out.
        val conns: MutableSet<HttpURLConnection> = ConcurrentHashMap.newKeySet()
        val mbps = coroutineScope {
            val workers = List(WORKERS) { launch(Dispatchers.IO) { worker(bytes, deadline, conns) } }
            var baseBytes = 0L
            var baseAt = 0L
            var hasBase = false
            var last = 0.0
            try {
                while (true) {
                    delay(TICK_MS)
                    val now = System.nanoTime()
                    if (!hasBase) {
                        if (now - start >= WARMUP_NS) {
                            baseBytes = bytes.get()
                            baseAt = now
                            hasBase = true
                        }
                    } else {
                        last = mbpsOf(bytes.get() - baseBytes, now - baseAt)
                        report(stage, last)
                    }
                    if (now >= deadline) break
                    // Workers only stop early on an error; averaging the bytes so far over the rest of the
                    // window would show a slower link instead of a failed test.
                    if (workers.all { it.isCompleted }) throw IOException("connection lost")
                }
            } finally {
                conns.forEach { it.disconnect() }
            }
            last
        }
        if (bytes.get() == 0L) throw IOException("no data")
        return mbps
    }

    private fun CoroutineScope.downloadWorker(counter: AtomicLong, deadline: Long, conns: MutableSet<HttpURLConnection>) {
        val buf = ByteArray(CHUNK)
        while (isActive && System.nanoTime() < deadline) {
            val c = URL("$BASE/__down?bytes=$DOWN_BYTES").openConnection() as HttpURLConnection
            conns += c
            // A fully read response is closed, not disconnected, so the next request reuses the connection
            // instead of paying for a new TLS handshake (the server caps one response well below 100 MB).
            var reusable = false
            try {
                c.connectTimeout = TIMEOUT_MS
                c.readTimeout = TIMEOUT_MS
                if (c.responseCode != 200) return
                val input = c.inputStream
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    counter.addAndGet(n.toLong())
                    if (!isActive || System.nanoTime() >= deadline) return
                }
                input.close()
                reusable = true
            } catch (e: IOException) {
                return
            } finally {
                conns -= c
                if (!reusable) c.disconnect()
            }
        }
    }

    private fun CoroutineScope.uploadWorker(counter: AtomicLong, deadline: Long, conns: MutableSet<HttpURLConnection>) {
        val buf = ByteArray(CHUNK)
        while (isActive && System.nanoTime() < deadline) {
            val c = URL("$BASE/__up").openConnection() as HttpURLConnection
            conns += c
            try {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setFixedLengthStreamingMode(UP_BYTES)
                c.setRequestProperty("Content-Type", "application/octet-stream")
                c.connectTimeout = TIMEOUT_MS
                c.readTimeout = TIMEOUT_MS
                val out = c.outputStream
                var sent = 0
                while (sent < UP_BYTES) {
                    val n = minOf(buf.size, UP_BYTES - sent)
                    out.write(buf, 0, n)
                    sent += n
                    counter.addAndGet(n.toLong())
                    if (!isActive || System.nanoTime() >= deadline) return
                }
                out.close()
                if (c.responseCode != 200) return
            } catch (e: IOException) {
                return
            } finally {
                conns -= c
                c.disconnect()
            }
        }
    }

    private fun mbpsOf(bytes: Long, ns: Long): Double = bytes * 8.0 / (ns / 1e9) / 1e6
}
