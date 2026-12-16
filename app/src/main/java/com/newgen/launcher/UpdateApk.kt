package com.newgen.launcher

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

object UpdateApk {
    private const val PREFIX = "newgen-update-"
    private const val PART_SUFFIX = ".part.apk"
    private const val APK_MIME = "application/vnd.android.package-archive"
    private const val MAX_SIZE = 64L * 1024 * 1024
    private val apkName = Regex("${PREFIX}[0-9a-f]{64}\\.apk")
    private val operations = Mutex()
    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(3, TimeUnit.MINUTES)
            .addInterceptor(::followGitHubRedirects)
            .build()
    }

    private data class ApprovedApk(val path: File, val size: Long, val modified: Long)

    @Volatile
    private var approved: ApprovedApk? = null

    /** Revalidates the complete private APK without opening a network connection. */
    suspend fun cached(context: Context, release: ReleaseCheck.Release): File? =
        withContext(Dispatchers.IO) {
            operations.withLock {
                findCachedApk(updatesDirectory(context), release) { verifyArchive(context, it, release) }
                    ?.let(::approve)
            }
        }

    /**
     * Reports whole transfer percentages on the IO thread. Cache hits skip the callback.
     * 100% means the transfer passed size and digest checks. APK verification follows.
     */
    suspend fun download(
        context: Context,
        release: ReleaseCheck.Release,
        onProgress: (Int) -> Unit = {}
    ): File =
        withContext(Dispatchers.IO) {
            operations.withLock {
                val apk = downloadTo(updatesDirectory(context), release, { fetch(release, it, onProgress) }) {
                    verifyArchive(context, it, release)
                }
                approve(apk)
            }
        }

    internal suspend fun downloadTo(
        directory: File,
        release: ReleaseCheck.Release,
        fetch: suspend (File) -> Unit,
        verifyArchive: (File) -> Unit
    ): File {
        directory.mkdir()
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) {
            throw IOException("Cannot open the private updates directory")
        }
        removeStaleFiles(directory, keep = null)
        val apk = findCachedApk(directory, release, verifyArchive) ?: run {
            val partial = File.createTempFile(PREFIX, PART_SUFFIX, directory)
            val destination = File(directory, cacheName(release))
            try {
                fetch(partial)
                currentCoroutineContext().ensureActive()
                verifyArchive(partial)
                currentCoroutineContext().ensureActive()
                Files.move(partial.toPath(), destination.toPath(), ATOMIC_MOVE)
                destination
            } finally {
                partial.delete()
            }
        }
        removeStaleFiles(directory, keep = apk)
        return apk
    }

    /** Opens the system installer for a file returned by download or cached in this process. */
    fun install(context: Context, file: File) {
        val directory = updatesDirectory(context)
        val apk = file.absoluteFile
        val expected = approved
        require(
            expected != null && apk == expected.path && apk.parentFile == directory &&
                apkName.matches(apk.name) && Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS) &&
                Files.isRegularFile(apk.toPath(), NOFOLLOW_LINKS) &&
                apk.length() == expected.size && apk.lastModified() == expected.modified
        ) { "Select a validated update APK first" }

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val installer = context.packageManager.resolveActivity(
            intent, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY
        )?.activityInfo ?: throw ActivityNotFoundException("No system APK installer available")
        intent.component = ComponentName(installer.packageName, installer.name)
        context.startActivity(intent)
    }

    private fun updatesDirectory(context: Context) = File(context.filesDir.canonicalFile, "updates")

    private fun cacheName(release: ReleaseCheck.Release): String = "$PREFIX${release.sha256}.apk"

    private fun approve(apk: File): File {
        approved = ApprovedApk(apk, apk.length(), apk.lastModified())
        return apk
    }

    // A failed transfer preserves any earlier complete APK. Only a verified APK replaces it.
    private fun removeStaleFiles(directory: File, keep: File?) {
        directory.listFiles()?.forEach { file ->
            val partial = file.name.startsWith(PREFIX) && file.name.endsWith(PART_SUFFIX)
            if (partial || (keep != null && file != keep && apkName.matches(file.name))) {
                file.delete()
            }
        }
    }

    internal suspend fun findCachedApk(
        directory: File,
        release: ReleaseCheck.Release,
        verifyArchive: (File) -> Unit
    ): File? {
        val apk = File(directory, cacheName(release))
        if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS)) return null
        if (!Files.isRegularFile(apk.toPath(), NOFOLLOW_LINKS) || apk.length() != release.size) {
            return null
        }
        val jobContext = currentCoroutineContext()
        return try {
            apk.inputStream().buffered().use { input ->
                copyVerified(input, null, release.size, release.sha256, checkActive = jobContext::ensureActive)
            }
            jobContext.ensureActive()
            verifyArchive(apk)
            jobContext.ensureActive()
            apk
        } catch (e: IOException) {
            jobContext.ensureActive()
            null
        }
    }

    private suspend fun fetch(release: ReleaseCheck.Release, partial: File, onProgress: (Int) -> Unit) {
        val request = Request.Builder()
            .url(release.url)
            .header("Accept-Encoding", "identity")
            .build()
        client.newCall(request).useCancellableResponse { response, checkActive ->
            if (response.code != 200) throw IOException("Update download returned HTTP ${response.code}")
            val body = response.body ?: throw IOException("Update response has no body")
            val length = body.contentLength()
            if (length != -1L && length != release.size) {
                throw IOException("Update response has the wrong content length")
            }
            body.byteStream().use { input ->
                partial.outputStream().buffered().use { output ->
                    copyVerified(input, output, release.size, release.sha256, onProgress, checkActive)
                }
            }
        }
    }

    internal suspend fun Call.useCancellableResponse(read: (Response, () -> Unit) -> Unit) {
        val call = this
        coroutineScope {
            // Keep the cancellation hook live until body consumption ends, including blocked reads.
            val cancellation = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
            try {
                ensureActive()
                call.execute().use { read(it, coroutineContext::ensureActive) }
                ensureActive()
            } catch (e: IOException) {
                ensureActive()
                throw e
            } finally {
                cancellation.cancel()
            }
        }
    }

    private fun followGitHubRedirects(chain: Interceptor.Chain): Response {
        var request = chain.request()
        repeat(4) {
            val response = chain.proceed(request)
            if (response.code !in setOf(301, 302, 303, 307, 308)) return response
            request = response.use {
                val url = it.header("Location")?.let(request.url::resolve)
                if (url == null || !isGitHubAssetUrl(url)) {
                    throw IOException("Untrusted update download redirect")
                }
                request.newBuilder().url(url).build()
            }
        }
        throw IOException("Too many update download redirects")
    }

    internal fun isGitHubAssetUrl(url: HttpUrl): Boolean =
        url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
            url.fragment == null && url.host in setOf(
                "release-assets.githubusercontent.com",
                "objects.githubusercontent.com",
                "github-releases.githubusercontent.com"
            )

    internal fun copyVerified(
        input: InputStream,
        output: OutputStream?,
        size: Long,
        sha256: String,
        onProgress: ((Int) -> Unit)? = null,
        checkActive: () -> Unit
    ) {
        if (size !in 1..MAX_SIZE) throw IOException("Invalid update size")
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var remaining = size
        var reported = 0
        checkActive()
        onProgress?.invoke(reported)
        while (remaining > 0) {
            checkActive()
            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (count <= 0) throw IOException("Update ended before its declared size")
            checkActive()
            digest.update(buffer, 0, count)
            output?.write(buffer, 0, count)
            remaining -= count
            if (onProgress != null) {
                val percent = ((size - remaining) * 100 / size).toInt().coerceAtMost(99)
                if (percent > reported) {
                    checkActive()
                    onProgress(percent)
                    reported = percent
                }
            }
        }
        checkActive()
        if (input.read() != -1) throw IOException("Update exceeds its declared size")
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != sha256) throw IOException("Update SHA-256 does not match the release")
        checkActive()
        onProgress?.invoke(100)
    }

    // Fire OS on API 28 only collects archive certificates when GET_SIGNATURES is set.
    // Still compare the current signers from signingInfo on API 28+, never signing history.
    @Suppress("DEPRECATION")
    internal fun signingFlags(sdk: Int): Int =
        if (sdk >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        } else {
            PackageManager.GET_SIGNATURES
        }

    private fun verifyArchive(context: Context, file: File, release: ReleaseCheck.Release) {
        val manager = context.packageManager
        val flags = signingFlags(Build.VERSION.SDK_INT)
        val installed = try {
            manager.getPackageInfo(context.packageName, flags)
        } catch (e: PackageManager.NameNotFoundException) {
            throw IOException("Cannot read the installed launcher", e)
        }
        try {
            val candidate = manager.getPackageArchiveInfo(file.absolutePath, flags)
                ?: throw IOException("Cannot read or verify the update APK")
            verifyIdentity(installed.identity(), candidate.identity(), context.packageName, release.tag)
        } catch (e: RuntimeException) {
            throw IOException("Cannot read or verify the update APK", e)
        }
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.identity(): ApkIdentity {
        val certificates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            signingInfo?.apkContentsSigners
        } else {
            signatures
        }
        return ApkIdentity(
            packageName,
            versionName,
            PackageInfoCompat.getLongVersionCode(this),
            certificates.orEmpty().map { it.toCharsString() }.toSet()
        )
    }

    internal data class ApkIdentity(
        val packageName: String?,
        val versionName: String?,
        val versionCode: Long,
        val signers: Set<String>
    )

    internal class SigningError(message: String) : IOException(message)

    internal fun verifyIdentity(
        installed: ApkIdentity,
        candidate: ApkIdentity,
        packageName: String,
        tag: String
    ) {
        if (installed.packageName != packageName || candidate.packageName != packageName) {
            throw IOException("Update package does not match the installed launcher")
        }
        if (candidate.versionName != tag.removePrefix("v") || candidate.versionCode <= installed.versionCode) {
            throw IOException("Update version does not match the release or is not newer")
        }
        if (installed.signers.isEmpty() || candidate.signers.isEmpty()) {
            throw SigningError("Cannot read signing certificate")
        }
        if (candidate.signers != installed.signers) {
            throw SigningError("Update signer mismatch")
        }
    }
}
