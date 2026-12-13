package com.newgen.launcher

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import okio.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicReference

class SpeedTestTest {
    @Test
    fun `warm-up and late bytes cannot make a measurement succeed`() {
        val clock = Clock()
        val window = SpeedTest.TransferWindow(clock::now)
        clock.atMs(999)
        window.record(1_000_000)
        clock.atMs(7_000)
        window.record(1_000_000)
        clock.atMs(7_250)
        window.record(1_000_000)

        val failure = assertThrows(IOException::class.java) { window.sample() }
        assertEquals("no data after warm-up", failure.message)
    }

    @Test
    fun `a stage with measured bytes still fails if progress stops`() {
        val clock = Clock()
        val window = SpeedTest.TransferWindow(clock::now)
        clock.atMs(1_500)
        window.record(1_000_000)
        clock.atMs(3_499)
        assertFalse(window.sample().done)
        window.record(0)
        clock.atMs(3_500)

        val failure = assertThrows(IOException::class.java) { window.sample() }
        assertEquals("transfer stalled", failure.message)
    }

    @Test
    fun `a stall is detected even if progress resumes between samples`() {
        val clock = Clock()
        val window = SpeedTest.TransferWindow(clock::now)
        clock.atMs(1_500)
        window.record(1_000_000)
        clock.atMs(3_500)
        window.record(1_000_000)

        assertThrows(IOException::class.java) { window.sample() }
    }

    @Test
    fun `all workers failing before the deadline is still a failure at the final sample`() {
        val clock = Clock()
        val window = SpeedTest.TransferWindow(clock::now)
        for (ms in 1_000L..6_000L step 1_000L) {
            clock.atMs(ms)
            window.record(1_000_000)
        }
        clock.atMs(6_999)
        repeat(4) { window.workerFinished() }
        clock.atMs(7_000)

        val failure = assertThrows(IOException::class.java) { window.sample() }
        assertEquals("connection lost", failure.message)
    }

    @Test
    fun `the final rate uses only the measured window even when sampled late`() {
        val clock = Clock(Long.MAX_VALUE - 500_000_000)
        val window = SpeedTest.TransferWindow(clock::now)
        clock.atMs(999)
        window.record(8_000_000)
        for (ms in 1_000L..6_000L step 1_000L) {
            clock.atMs(ms)
            window.record(1_000_000)
        }
        clock.atMs(6_500)
        repeat(3) { window.workerFinished() }
        assertTrue(window.hasTime())
        assertFalse(window.sample().done)
        clock.atMs(7_000)
        window.workerFinished()
        clock.atMs(7_250)
        window.record(8_000_000)

        val result = window.sample()
        assertFalse(window.hasTime())
        assertTrue(result.done)
        assertEquals(8.0, checkNotNull(result.mbps), 0.0)
    }

    @Test(timeout = 10_000)
    fun `cancelling the caller does not wait for HTTP cleanup`() {
        runBlocking {
            val callerThread = Thread.currentThread()
            val call = BlockingCancelCall()
            val worker = launch(start = CoroutineStart.UNDISPATCHED) {
                SpeedTest.readResponse(call) { error("unexpected response") }
            }

            try {
                assertTrue(call.isExecuted())
                worker.cancel()
                worker.join()

                assertTrue(worker.isCancelled)
                assertTrue(call.cancelStarted.await(5, SECONDS))
                assertNotSame(callerThread, call.cancelThread.get())
            } finally {
                call.allowCancel.countDown()
            }
        }
    }

    private class Clock(private val start: Long = 0L) {
        private var elapsed = 0L

        fun now(): Long = start + elapsed

        fun atMs(ms: Long) {
            elapsed = ms * 1_000_000
        }
    }

    private class BlockingCancelCall : Call {
        val cancelStarted = CountDownLatch(1)
        val allowCancel = CountDownLatch(1)
        val cancelThread = AtomicReference<Thread>()
        private var executed = false

        override fun request(): Request = Request.Builder().url("https://example.invalid").build()
        override fun execute(): Response = error("unexpected synchronous call")
        override fun enqueue(responseCallback: Callback) {
            executed = true
        }
        override fun cancel() {
            cancelThread.set(Thread.currentThread())
            cancelStarted.countDown()
            allowCancel.await()
        }
        override fun isExecuted(): Boolean = executed
        override fun isCanceled(): Boolean = cancelStarted.count == 0L
        override fun timeout(): Timeout = Timeout.NONE
        override fun clone(): Call = BlockingCancelCall()
    }
}
