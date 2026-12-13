package com.newgen.launcher

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReleaseCheckTest {
    // Metadata of the published v1.4 APK. No live network dependencies.
    private val url = "https://github.com/NASTYWORKZ/Newgen-Launcher/releases/download/v1.4/NewGen-1.4.apk"
    private val sha = "930f6788f073f8ea24e54fd0a402511fc9902ded2dad782c410758aaba5e008c"
    private val asset = JSONObject().put("name", "NewGen-1.4.apk").put("state", "uploaded")
        .put("size", 4884828).put("browser_download_url", url).put("digest", "sha256:$sha")
    private val release = JSONObject().put("tag_name", "v1.4").put("draft", false)
        .put("prerelease", false).put("assets", JSONArray().put(asset))

    @Test fun matchesPublishedAssetAndSkipsExistingOrOlderBuilds() {
        assertEquals(ReleaseCheck.Release("v1.4", url, 4884828, sha), ReleaseCheck.parse(release, "1.3"))
        assertNull(ReleaseCheck.parse(release, "1.4"))
        assertNull(ReleaseCheck.parse(release, "1.5"))
    }

    @Test fun rejectsUnpublishedBuildsAndMalformedTags() {
        for (field in listOf("draft", "prerelease")) {
            assertThrows(IllegalArgumentException::class.java) { ReleaseCheck.parse(release.put(field, true), "1.3") }
            release.put(field, false)
        }
        assertThrows(IllegalArgumentException::class.java) { ReleaseCheck.parse(release.put("tag_name", "v1.5-beta"), "1.3") }
    }

    @Test fun onlyOneMatchingVerifiedApkCanBeSelected() {
        for ((key, bad) in listOf(
            "name" to "other.apk", "state" to "pending", "size" to 0, "size" to 67108865,
            "digest" to "sha1:$sha", "digest" to "sha256:123", "digest" to JSONObject.NULL,
            "browser_download_url" to url.replace("github.com", "github.com.example.org"),
            "browser_download_url" to url.replace("https:", "http:"),
            "browser_download_url" to url.replace("/v1.4/", "/v1.5/"),
        )) {
            val edited = JSONObject(release.toString())
            edited.getJSONArray("assets").getJSONObject(0).put(key, bad)
            assertTrue("$key = $bad", runCatching { ReleaseCheck.parse(edited, "1.3") }.isFailure)
        }
        release.getJSONArray("assets").put(asset)
        assertTrue(runCatching { ReleaseCheck.parse(release, "1.3") }.isFailure)
    }

    @Test fun dailyCheckHandlesClockChangesAndOverdueChecks() {
        val now = 100_000_000L
        assertEquals(0L, LauncherUpdates.waitForCheck(now, 0))
        assertEquals(0L, LauncherUpdates.waitForCheck(now, now))
        assertEquals(600L, LauncherUpdates.waitForCheck(now, now + 600))
        assertEquals(0L, LauncherUpdates.waitForCheck(now, now + 86_400_001L))
    }

    @Test fun previousBackupsStillLoadAndOptOutRoundTrips() {
        val disabled = LauncherBackup(ShowcaseSettings(autoUpdates = false), emptyList(), emptySet())
        assertEquals(disabled, LauncherBackup.read(disabled.encode().byteInputStream()))
        val old = JSONObject(disabled.encode()).apply { remove("autoUpdates") }
        assertTrue(LauncherBackup.read(old.toString().byteInputStream()).settings.autoUpdates)
    }
}
