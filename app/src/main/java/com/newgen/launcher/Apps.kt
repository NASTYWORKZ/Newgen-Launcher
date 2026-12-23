package com.newgen.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.util.AtomicFile
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.ImageRequest
import coil.size.Scale
import java.io.File
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable

data class AppEntry(
    val packageName: String,
    val label: String,
    val banner: Drawable?,
    val icon: Drawable?,
) {
    companion object {
        /** Sentinel for the "All apps" tile at the end of the favourites row. */
        const val ALL_APPS = "__all_apps__"
        /** Sentinel for the background-options (gear) tile, last in the row. */
        const val SETTINGS = "__settings__"
    }

    val isSpecial get() = packageName == ALL_APPS || packageName == SETTINGS

    /** Highlight colour taken from the tile's artwork. */
    val accent get() = if (isSpecial) GlowView.NEUTRAL else GlowView.dominantColor(packageName, banner ?: icon)
}

class AppRepository(private val context: Context) {
    private val pm: PackageManager = context.packageManager
    private val prefs = context.getSharedPreferences("launcher", Context.MODE_PRIVATE)
    /** Last built entry per package, reused while its update time and launch activity are unchanged. */
    private val entryCache = HashMap<String, CachedEntry>()

    private class CachedEntry(val updated: Long?, val activity: String, val entry: AppEntry)

    fun hidden(): Set<String> = prefs.getStringSet("hidden", emptySet()).orEmpty().toSet()

    fun saveHidden(packages: Set<String>) {
        prefs.edit().putStringSet("hidden", packages).apply()
    }

    private fun artwork(pkg: String) = File(context.filesDir, "tile-$pkg.dat")

    fun hasArtwork(pkg: String) = artwork(pkg).exists()

    @Synchronized
    fun resetArtwork(pkg: String) {
        AtomicFile(artwork(pkg)).delete()
        entryCache.remove(pkg)
    }

    /** Store a small private copy. A picker grant need not survive a reboot or a file move. */
    suspend fun importArtwork(pkg: String, uri: Uri, icon: Boolean) {
        require(uri.scheme == "content")
        val request = ImageRequest.Builder(context).data(uri).allowHardware(false)
            .size(if (icon) 128 else 384, if (icon) 128 else 216)
            .scale(Scale.FIT).build()
        val drawable = (context.imageLoader.execute(request) as coil.request.SuccessResult).drawable
        val bitmap = drawable.toBitmap()
        val file = AtomicFile(artwork(pkg))
        synchronized(this) {
            val out = file.startWrite()
            try {
                out.write(if (icon) 1 else 0)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                file.finishWrite(out)
                entryCache.remove(pkg)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        }
    }

    private fun customEntry(pkg: String, label: String): AppEntry? {
        if (!hasArtwork(pkg)) return null
        return runCatching {
            AtomicFile(artwork(pkg)).openRead().use { input ->
                val icon = input.read() == 1
                val art = BitmapDrawable(context.resources, requireNotNull(BitmapFactory.decodeStream(input)))
                if (icon) AppEntry(pkg, label, null, art) else AppEntry(pkg, label, art, null)
            }
        }.getOrNull()
    }

    /** All launchable apps (leanback + regular launcher), deduped by package, sorted by label. */
    @Synchronized
    fun loadApps(): List<AppEntry> {
        val byPackage = LinkedHashMap<String, ResolveInfo>()
        val leanback = query(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val launcher = query(Intent.CATEGORY_LAUNCHER)
        for (ri in leanback + launcher) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == context.packageName) continue
            byPackage.putIfAbsent(pkg, ri)
        }
        val entries = byPackage.values.map { ri ->
            val ai = ri.activityInfo
            val updated = runCatching { pm.getPackageInfo(ai.packageName, 0).lastUpdateTime }.getOrNull()
            val cached = entryCache[ai.packageName]
            if (cached != null && updated != null && cached.updated == updated && cached.activity == ai.name) {
                cached.entry
            } else {
                val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { ai.packageName }
                val entry = customEntry(ai.packageName, label) ?: run {
                    val banner = runCatching { ai.loadBanner(pm) ?: ai.applicationInfo.loadBanner(pm) }.getOrNull()
                    AppEntry(ai.packageName, label, banner,
                        if (banner == null) runCatching { ri.loadIcon(pm) }.getOrNull() else null)
                }
                GlowView.precompute(entry.packageName, entry.banner ?: entry.icon)
                entryCache[ai.packageName] = CachedEntry(updated, ai.name, entry)
                entry
            }
        }
        entryCache.keys.retainAll(byPackage.keys)
        return entries.sortedBy { it.label.lowercase() }
    }

    private fun query(category: String): List<ResolveInfo> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
        return pm.queryIntentActivities(intent, 0)
    }

    fun launchIntent(pkg: String): Intent? =
        (pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg))
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    fun isInstalled(pkg: String): Boolean =
        runCatching { pm.getApplicationInfo(pkg, 0); true }.getOrDefault(false)

    /** Ordered favourite packages; prefilled on first run. */
    fun favourites(): MutableList<String> {
        if (!prefs.getBoolean(KEY_INIT, false)) {
            val initial = DEFAULT_FAVOURITES.filter { isInstalled(it) }
                .distinctBy { if (it.startsWith("com.google.android.youtube")) "yt" else it }
            saveFavourites(initial)
        }
        return prefs.getString(KEY_FAVS, "").orEmpty()
            .split(',').filter { it.isNotBlank() }.toMutableList()
    }

    fun saveFavourites(list: List<String>) {
        prefs.edit().putString(KEY_FAVS, list.joinToString(",")).putBoolean(KEY_INIT, true).apply()
    }

    companion object {
        private const val KEY_FAVS = "favourites"
        private const val KEY_INIT = "favourites_initialised"
        private val DEFAULT_FAVOURITES = listOf(
            "com.nuvio.tv",
            "com.spotify.tv.android",
            "com.soundcloud.android",
            "org.smarttube.stable",
            "com.google.android.youtube.tv",
            "com.google.android.youtube.googletv",
            "com.google.android.youtube",
        )
    }
}

/** Reorder the visible packages without disturbing favourites missing from a partial scan. */
internal fun reorderedFavourites(saved: List<String>, visible: List<String>, from: Int, to: Int): List<String>? {
    if (from !in visible.indices || to !in visible.indices) return null
    val moved = visible.toMutableList()
    moved.add(to, moved.removeAt(from))
    val shown = visible.toSet()
    if (saved.filter { it in shown } != visible) return null
    val next = moved.iterator()
    return saved.map { if (it in shown) next.next() else it }
}
