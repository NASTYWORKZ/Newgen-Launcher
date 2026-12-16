package com.newgen.launcher

import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS

class UpdateApkTest {
    @get:Rule val temporary = TemporaryFolder()

    private val bytes = "abc".toByteArray()
    private val release = ReleaseCheck.Release(
        "v1.5", "https://github.com/NASTYWORKZ/Newgen-Launcher/releases/download/v1.5/NewGen-1.5.apk",
        3, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    )
    private val cacheName = "newgen-update-${release.sha256}.apk"

    @Test
    @Suppress("DEPRECATION")
    fun `Fire OS archive parsing requests certificate collection and current signers`() {
        assertEquals(PackageManager.GET_SIGNATURES, UpdateApk.signingFlags(27))
        val both = PackageManager.GET_SIGNATURES or PackageManager.GET_SIGNING_CERTIFICATES
        assertEquals(both, UpdateApk.signingFlags(28))
        assertEquals(both, UpdateApk.signingFlags(34))
    }

    @Test
    fun `stream reports each whole percentage once across short reads`() {
        val payload = "a".repeat(1000).toByteArray()
        val progress = mutableListOf<Int>()
        val input = object : ByteArrayInputStream(payload) {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                super.read(buffer, offset, minOf(length, 3))
        }
        val output = ByteArrayOutputStream()
        UpdateApk.copyVerified(
            input, output, payload.size.toLong(),
            "41edece42d63e8d9bf515a9ba6932e1c20cbc9f5a5d134645adb5db1b9737ea3",
            onProgress = { progress += it }
        ) {}
        assertEquals((0..100).toList(), progress)
        assertArrayEquals(payload, output.toByteArray())
    }

    @Test
    fun `failed stream validation never reports completion`() {
        for (payload in listOf("ab", "abcd", "xyz")) {
            val progress = mutableListOf<Int>()
            assertThrows(IOException::class.java) {
                UpdateApk.copyVerified(
                    payload.byteInputStream(), ByteArrayOutputStream(), release.size, release.sha256,
                    onProgress = { progress += it }
                ) {}
            }
            assertEquals(listOf(0, if (payload == "ab") 66 else 99), progress)
        }
    }

    @Test
    fun `stream accepts the exact length and digest and bounds overlong input`() {
        val output = ByteArrayOutputStream()
        UpdateApk.copyVerified(bytes.inputStream(), output, release.size, release.sha256) {}
        assertArrayEquals(bytes, output.toByteArray())

        output.reset()
        val overlong = "abcdmore".byteInputStream()
        assertThrows(IOException::class.java) {
            UpdateApk.copyVerified(overlong, output, release.size, release.sha256) {}
        }
        assertArrayEquals(bytes, output.toByteArray())
        assertEquals('m'.code, overlong.read())

        for (input in listOf("ab", "xyz")) {
            assertThrows(IOException::class.java) {
                UpdateApk.copyVerified(input.byteInputStream(), null, release.size, release.sha256) {}
            }
        }
        assertThrows(IOException::class.java) {
            UpdateApk.copyVerified(bytes.inputStream(), null, 64L * 1024 * 1024 + 1, release.sha256) {}
        }
    }

    @Test
    fun `cache lookup validates bytes and archive and download reuses the file offline`() {
        runBlocking {
            val directory = temporary.newFolder()
            val apk = File(directory, cacheName)
            assertNull(UpdateApk.findCachedApk(directory, release) { error("No archive") })
            apk.writeText("xyz")
            assertNull(UpdateApk.findCachedApk(directory, release) { error("Wrong digest") })
            apk.writeBytes(bytes)
            assertNull(UpdateApk.findCachedApk(directory, release) { throw IOException("Wrong signer") })

            val abandoned = File(directory, "newgen-update-42.part.apk").apply { writeText("partial") }
            val stale = File(directory, "newgen-update-${"0".repeat(64)}.apk").apply { writeBytes(bytes) }
            val unrelated = File(directory, "unrelated.apk").apply { writeBytes(bytes) }
            val cached = UpdateApk.findCachedApk(directory, release) { assertEquals(apk, it) }
            assertEquals(apk, cached)
            val reused = UpdateApk.downloadTo(directory, release, { error("Network fetch on cache hit") }) {
                assertEquals(apk, it)
            }
            assertEquals(apk, reused)
            assertFalse(abandoned.exists())
            assertFalse(stale.exists())
            assertTrue(unrelated.exists())
        }
    }

    @Test
    fun `failed archive validation removes the partial and only a validated retry is published`() {
        val directory = temporary.newFolder()
        val stale = File(directory, "newgen-update-${"0".repeat(64)}.apk").apply { writeBytes(bytes) }
        assertThrows(IOException::class.java) {
            runBlocking {
                UpdateApk.downloadTo(directory, release, { it.writeBytes(bytes) }) {
                    assertTrue(it.name.endsWith(".part.apk"))
                    throw IOException("Wrong version")
                }
            }
        }
        assertEquals(setOf(stale), directory.listFiles()!!.toSet())

        val apk = runBlocking {
            UpdateApk.downloadTo(directory, release, { it.writeBytes(bytes) }) {
                assertTrue(it.name.endsWith(".part.apk"))
                assertFalse(File(directory, cacheName).exists())
            }
        }
        assertEquals(cacheName, apk.name)
        assertArrayEquals(bytes, apk.readBytes())
        assertEquals(setOf(apk), directory.listFiles()!!.toSet())
    }

    @Test
    fun `archive must match the package tag newer long version code and exact signer set`() {
        val packageName = "com.newgen.launcher"
        val installed = UpdateApk.ApkIdentity(packageName, "1.4", Int.MAX_VALUE.toLong(), setOf("a", "b"))
        val candidate = installed.copy(versionName = "1.5", versionCode = installed.versionCode + 1)
        UpdateApk.verifyIdentity(installed, candidate.copy(signers = setOf("b", "a")), packageName, release.tag)

        for (wrong in listOf(
            candidate.copy(packageName = "com.example"),
            candidate.copy(versionName = "v1.5"),
            candidate.copy(versionCode = installed.versionCode),
            candidate.copy(versionCode = installed.versionCode - 1),
            candidate.copy(signers = emptySet()),
            candidate.copy(signers = setOf("a")),
            candidate.copy(signers = setOf("a", "b", "c"))
        )) {
            assertThrows(IOException::class.java) {
                UpdateApk.verifyIdentity(installed, wrong, packageName, release.tag)
            }
        }
    }

    @Test
    fun `redirect targets must stay on the HTTPS GitHub asset hosts`() {
        assertTrue(UpdateApk.isGitHubAssetUrl("https://release-assets.githubusercontent.com/a?sig=x".toHttpUrl()))
        for (url in listOf(
            "http://release-assets.githubusercontent.com/a",
            "https://release-assets.githubusercontent.com:444/a",
            "https://user@release-assets.githubusercontent.com/a",
            "https://release-assets.githubusercontent.com.example.com/a",
            "https://github.com/a"
        )) {
            assertFalse(UpdateApk.isGitHubAssetUrl(url.toHttpUrl()))
        }
    }

    @Test(timeout = 10_000)
    fun `cancellation reaches the call while reading the body and removes the partial`() {
        runBlocking {
            val directory = temporary.newFolder()
            val reading = CountDownLatch(1)
            val cancelled = CountDownLatch(1)
            val progress = mutableListOf<Int>()
            val call = object : Call {
                override fun request() = Request.Builder().url(release.url).build()
                override fun execute(): Response = Response.Builder()
                    .request(request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(bytes.toResponseBody()).build()
                override fun cancel() = cancelled.countDown()
                override fun enqueue(responseCallback: Callback) = error("Unexpected enqueue")
                override fun isExecuted() = reading.count == 0L
                override fun isCanceled() = cancelled.count == 0L
                override fun timeout() = Timeout.NONE
                override fun clone(): Call = error("Unexpected clone")
            }
            val worker = launch(Dispatchers.IO) {
                UpdateApk.downloadTo(directory, release, { partial ->
                    with(UpdateApk) {
                        call.useCancellableResponse { _, checkActive ->
                            val input = object : ByteArrayInputStream(bytes) {
                                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                                    if (pos > 0) {
                                        reading.countDown()
                                        check(cancelled.await(5, SECONDS)) { "Call did not cancel" }
                                    }
                                    return super.read(buffer, offset, 1)
                                }
                            }
                            partial.outputStream().use { output ->
                                UpdateApk.copyVerified(
                                    input, output, release.size, release.sha256,
                                    onProgress = { progress += it }, checkActive = checkActive
                                )
                            }
                        }
                    }
                }) { error("Cancelled transfer reached APK validation") }
            }
            assertTrue(reading.await(3, SECONDS))
            worker.cancel()
            worker.join()
            assertTrue(worker.isCancelled)
            assertTrue(call.isCanceled())
            assertEquals(listOf(0, 33), progress)
            assertTrue(directory.listFiles()!!.isEmpty())
        }
    }
}
