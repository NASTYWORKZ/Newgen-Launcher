package com.newgen.launcher

import android.content.Context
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
}

class AppRepository(private val context: Context) {
    private val pm: PackageManager = context.packageManager
    private val prefs = context.getSharedPreferences("launcher", Context.MODE_PRIVATE)
    /** Last built entry per package, reused while its update time and launch activity are unchanged. */
    private val entryCache = HashMap<String, CachedEntry>()

    private class CachedEntry(val updated: Long?, val activity: String, val entry: AppEntry)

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
                val banner = runCatching { ai.loadBanner(pm) ?: ai.applicationInfo.loadBanner(pm) }.getOrNull()
                val entry = AppEntry(
                    packageName = ai.packageName,
                    label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { ai.packageName },
                    banner = banner,
                    icon = if (banner == null) runCatching { ri.loadIcon(pm) }.getOrNull() else null,
                )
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
        return runCatching { pm.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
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
            prefs.edit().putBoolean(KEY_INIT, true).apply()
        }
        return prefs.getString(KEY_FAVS, "").orEmpty()
            .split(',').filter { it.isNotBlank() }.toMutableList()
    }

    fun saveFavourites(list: List<String>) {
        prefs.edit().putString(KEY_FAVS, list.joinToString(",")).apply()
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
