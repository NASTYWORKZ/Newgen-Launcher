package com.newgen.launcher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Main-thread controller with one job for checks. Only an explicit Install opens system UI. */
class LauncherUpdates(private val context: Context, private val scope: CoroutineScope) {
    val installed = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var timer: Job? = null
    private var work: Job? = null
    private var automatic = false
    private var ready: File? = null
    private var candidate: ReleaseCheck.Release? = runCatching {
        val tag = prefs.getString("tag", null) ?: return@runCatching null
        if (!ReleaseCheck.newer(tag, installed)) return@runCatching null
        ReleaseCheck.Release(tag, prefs.getString("url", null).orEmpty(), prefs.getLong("size", 0),
            prefs.getString("sha", null).orEmpty())
    }.getOrNull()

    data class Status(val message: String, val tag: String? = null, val canInstall: Boolean = false, val progress: Int? = null)
    private val mutableStatus = MutableStateFlow(Status("Check now"))
    val status = mutableStatus.asStateFlow()

    init {
        // An upgrade should invalidate the previous check and discard the installed package.
        if (prefs.getString("version", null) != installed && candidate == null) {
            prefs.edit().clear().putString("version", installed).apply()
            work = scope.launch {
                withContext(Dispatchers.IO) {
                    File(context.filesDir, "updates").listFiles()?.forEach { if (it.isFile) it.delete() }
                }
            }
        }
        candidate?.let { release ->
            perform("Checking file…") {
                ready = UpdateApk.cached(context, release)
                displayCandidate(release)
            }
        }
    }

    fun schedule(enabled: Boolean, foreground: Boolean) {
        automatic = enabled
        timer?.cancel()
        if (!enabled || !foreground) return
        timer = scope.launch {
            while (isActive) {
                val wait = waitForCheck(System.currentTimeMillis(), prefs.getLong("next", 0))
                if (wait == 0L) {
                    checkNow()
                    work?.join()
                } else {
                    // Re-evaluate on clock changes and when a manual check changes the schedule.
                    delay(minOf(wait, HOUR))
                }
            }
        }
    }

    fun checkNow() = perform("Checking GitHub…") {
        val release = ReleaseCheck.latest(installed)
        candidate = release
        ready = null
        prefs.edit().clear().putString("version", installed)
            .putLong("next", System.currentTimeMillis() + DAY)
            .putString("tag", release?.tag).putString("url", release?.url)
            .putLong("size", release?.size ?: 0).putString("sha", release?.sha256).apply()
        if (release == null) {
            mutableStatus.value = Status("Up to date")
        } else {
            ready = UpdateApk.cached(context, release)
            if (ready == null && automatic && connectivity?.isActiveNetworkMetered == false) {
                download(release)
            } else displayCandidate(release)
        }
    }

    fun select() {
        if (work?.isCompleted == false) return
        val release = candidate
        val file = ready
        when {
            release == null -> checkNow()
            file == null -> perform("Downloading…") { download(release) }
            !file.isFile -> {
                ready = null
                displayCandidate(release)
            }
            else -> openInstaller(file)
        }
    }

    private suspend fun download(release: ReleaseCheck.Release) {
        mutableStatus.value = Status("Downloading ${release.tag}…", release.tag)
        try {
            ready = UpdateApk.download(context, release) { percent ->
                // StateFlow is thread-safe. Inline callbacks finish before the terminal status.
                mutableStatus.value = Status("Downloading ${release.tag}… $percent%", release.tag, progress = percent)
            }
        } catch (e: CancellationException) {
            displayCandidate(release)
            throw e
        }
        displayCandidate(release)
    }

    private fun displayCandidate(release: ReleaseCheck.Release) {
        val action = if (ready == null) "Download" else "Install"
        mutableStatus.value = Status("$action ${release.tag}", release.tag, ready != null)
    }

    private fun perform(message: String, block: suspend () -> Unit) {
        if (work?.isCompleted == false) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            mutableStatus.value = Status(message, candidate?.tag)
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("NewGen", "Update check or download failed", e)
                prefs.edit().putLong("next", System.currentTimeMillis() + HOUR).apply()
                val release = candidate
                if (release == null) mutableStatus.value = Status("Check failed · Retry")
                else if (ready != null) displayCandidate(release)
                else if (e is UpdateApk.SigningError) mutableStatus.value = Status("${e.message} · Retry", release.tag)
                else mutableStatus.value = Status("Retry download", release.tag)
            }
        }
        work = job
        job.start()
    }

    private fun openInstaller(file: File) {
        try {
            if (!context.packageManager.canRequestPackageInstalls()) {
                val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                try {
                    context.startActivity(settings)
                    toast("Allow NewGen to install apps, then select Install again")
                    return
                } catch (_: ActivityNotFoundException) {
                    // Some TVs only expose this permission through the system installer.
                }
            }
            UpdateApk.install(context, file)
        } catch (_: ActivityNotFoundException) {
            toast("Installer unavailable. Download from ${ReleaseCheck.PAGE}")
        } catch (_: SecurityException) {
            toast("Allow NewGen to install unknown apps in TV settings")
        } catch (_: IllegalArgumentException) {
            ready = null
            candidate?.let(::displayCandidate)
            toast("Update file unavailable. Select Download again")
        }
    }

    private fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    companion object {
        private const val HOUR = 3_600_000L
        private const val DAY = 24 * HOUR
        internal fun waitForCheck(now: Long, next: Long): Long =
            if (next <= now || next - now > DAY) 0 else next - now
    }
}
