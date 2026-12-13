package com.newgen.launcher

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object ReleaseCheck {
    private const val PROJECT = "NASTYWORKZ/Newgen-Launcher"
    const val PAGE = "https://github.com/$PROJECT/releases/latest"

    data class Release(val tag: String, val url: String, val size: Long, val sha256: String) {
        init {
            require(tag.matches(Regex("""v\d+(\.\d+){1,3}""")))
            val name = "NewGen-${tag.drop(1)}.apk"
            require(url == "https://github.com/$PROJECT/releases/download/$tag/$name")
            require(size in 1..64L * 1024 * 1024)
            require(sha256.matches(Regex("[0-9a-f]{64}")))
        }
    }

    /** The latest stable GitHub release, never a source archive or an arbitrary attachment. */
    suspend fun latest(installed: String): Release? = withContext(Dispatchers.IO) {
        val c = URL("https://api.github.com/repos/$PROJECT/releases/latest").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 5000
            c.readTimeout = 8000
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.setRequestProperty("User-Agent", "NewGen-Launcher")
            check(c.responseCode == 200)
            c.inputStream.bufferedReader().use { parse(JSONObject(it.readText()), installed) }
        } finally {
            c.disconnect()
        }
    }

    internal fun parse(json: JSONObject, installed: String): Release? {
        require(!json.getBoolean("draft") && !json.getBoolean("prerelease"))
        val tag = json.getString("tag_name")
        if (!newer(tag, installed)) return null
        val name = "NewGen-${tag.removePrefix("v")}.apk"
        val assets = json.getJSONArray("assets")
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
            .single { it.getString("name") == name && it.getString("state") == "uploaded" }
        val digest = apk.getString("digest")
        require(digest.startsWith("sha256:"))
        return Release(tag, apk.getString("browser_download_url"), apk.getLong("size"), digest.drop(7))
    }

    /** The project's stable release tags are v1.3, v1.4, etc. Compare numerically. */
    fun newer(tag: String, installed: String): Boolean {
        fun version(s: String): List<Int> {
            require(Regex("""v?\d+(\.\d+){1,3}""").matches(s))
            return s.removePrefix("v").split('.').map(String::toInt)
        }
        val next = version(tag)
        val now = version(installed)
        for (i in 0..3) {
            val diff = (next.getOrNull(i) ?: 0).compareTo(now.getOrNull(i) ?: 0)
            if (diff != 0) return diff > 0
        }
        return false
    }
}
