package com.newgen.launcher

import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Register before onStart so results also reach a launcher recreated while a picker is open. */
class LauncherFiles(
    private val activity: AppCompatActivity,
    private val scope: CoroutineScope,
    private val apps: AppRepository,
    private val snapshot: () -> LauncherBackup,
    private val restore: (LauncherBackup) -> Unit,
    private val reload: () -> Unit,
) {
    private var packageName: String? = null
    private var icon = false

    init {
        val state = activity.savedStateRegistry
        state.consumeRestoredStateForKey("artwork")?.let {
            packageName = it.getString("package")
            icon = it.getBoolean("icon")
        }
        state.registerSavedStateProvider("artwork") {
            Bundle().apply {
                putString("package", packageName)
                putBoolean("icon", icon)
            }
        }
    }

    private val artwork = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val pkg = packageName
        val asIcon = icon
        packageName = null
        if (pkg != null && uri != null) runFileAction("Cannot read this image") {
            withContext(Dispatchers.IO) { apps.importArtwork(pkg, uri, asIcon) }
            reload()
        }
    }
    private val export = activity.registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) runFileAction("Could not save backup") {
            val data = snapshot()
            withContext(Dispatchers.IO) {
                requireContent(uri)
                requireNotNull(activity.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                    it.write(data.encode())
                }
            }
            message("Backup saved")
        }
    }
    private val restorePicker = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runFileAction("Could not read a valid NewGen backup") {
            val data = withContext(Dispatchers.IO) {
                requireContent(uri)
                requireNotNull(activity.contentResolver.openInputStream(uri)).use { LauncherBackup.read(it) }
            }
            AlertDialog.Builder(activity)
                .setTitle("Restore NewGen settings?")
                .setMessage("Replace current settings, favourites and hidden apps with this backup " +
                    "(${data.favourites.size} favourites, ${data.hidden.size} hidden)? Custom artwork stays on this device.")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Restore") { _, _ -> restore(data); message("Settings restored") }
                .show()
        }
    }

    fun choose(pkg: String, asIcon: Boolean) = pick {
        packageName = pkg
        icon = asIcon
        artwork.launch(arrayOf("image/*"))
    }

    fun reset(pkg: String) = runFileAction("Could not reset artwork") {
        withContext(Dispatchers.IO) { apps.resetArtwork(pkg) }
        reload()
    }

    fun save() = pick { export.launch("NewGen-backup.json") }
    fun load() = pick { restorePicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }

    private fun requireContent(uri: Uri) = require(uri.scheme == "content")

    private fun pick(action: () -> Unit) {
        try {
            action()
        } catch (e: ActivityNotFoundException) {
            message("No file picker installed")
        } catch (e: SecurityException) {
            message("File picker unavailable")
        }
    }

    private fun runFileAction(error: String, action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(error)
            }
        }
    }

    private fun message(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
}
