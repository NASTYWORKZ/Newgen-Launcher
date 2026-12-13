package com.newgen.launcher

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object ReleaseCheck {
    private const val PROJECT = "NASTYWORKZ/Newgen-Launcher"
    const val PAGE = "https://github.com/$PROJECT/releases/latest"

    suspend fun latest(): String = withContext(Dispatchers.IO) {
        val c = URL("https://api.github.com/repos/$PROJECT/releases/latest").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 5000
            c.readTimeout = 8000
            c.setRequestProperty("User-Agent", "NewGen-Launcher")
            check(c.responseCode == 200)
            c.inputStream.bufferedReader().use { JSONObject(it.readText()).getString("tag_name") }
        } finally {
            c.disconnect()
        }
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
