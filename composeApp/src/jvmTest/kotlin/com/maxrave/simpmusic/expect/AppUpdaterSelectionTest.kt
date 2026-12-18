package com.maxrave.simpmusic.expect

import com.maxrave.simpmusic.utils.isNewerRelease
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppUpdaterSelectionTest {
    private fun release(
        tag: String,
        vararg assets: String,
        published: String = "2026-11-28T00:00:00Z",
        draft: Boolean = false,
        prerelease: Boolean = false,
    ) = """{"tag_name":"$tag","draft":$draft,"prerelease":$prerelease,"published_at":"$published","assets":[${assets.joinToString(",") { """{"name":"$it"}""" }}]}"""

    private fun list(vararg releases: String) = Json.parseToJsonElement("[${releases.joinToString(",")}]").jsonArray

    private fun pick(
        releases: kotlinx.serialization.json.JsonArray,
        platform: UpdatePlatform,
    ) = selectPlatformRelease(releases, platform)?.get("tag_name")?.jsonPrimitive?.contentOrNull

    // Newest first, as GitHub lists them: the PC release is the newest of all.
    private val published =
        list(
            release("pc-v2.6.58-heyjarvis", "SimpMusic-HeyJarvis-v2.6.58-Windows-x64.zip"),
            release("android-v2.6.57-heyjarvis", "SimpMusic-HeyJarvis-v2.6.57-arm64-release.apk"),
            release("android-v2.6.52-heyjarvis", "SimpMusic-HeyJarvis-v2.6.52-arm64-release.apk"),
            release("v2.6.57-heyjarvis", "SimpMusic-HeyJarvis-v2.6.57-Windows-x64.zip"),
            release("v2.6.52-heyjarvis", "SimpMusic-HeyJarvis-v2.6.52-arm64-release.apk", "SimpMusic-HeyJarvis-v2.6.52-Windows-x64.zip"),
        )

    @Test
    fun `each platform gets its own newest release even when the other one is newer`() {
        assertEquals("android-v2.6.57-heyjarvis", pick(published, UpdatePlatform.ANDROID))
        assertEquals("pc-v2.6.58-heyjarvis", pick(published, UpdatePlatform.WINDOWS))
    }

    @Test
    fun `a newer Android release never reaches PC and a newer PC release never reaches Android`() {
        val androidNewest =
            list(
                release("android-v2.6.60-heyjarvis", "app.apk"),
                release("pc-v2.6.58-heyjarvis", "SimpMusic-Windows-x64.zip"),
            )
        assertEquals("pc-v2.6.58-heyjarvis", pick(androidNewest, UpdatePlatform.WINDOWS))
        assertEquals("android-v2.6.60-heyjarvis", pick(androidNewest, UpdatePlatform.ANDROID))
    }

    @Test
    fun `the highest version wins, not the first listed or the last published`() {
        val shuffled =
            list(
                release("android-v2.6.9-heyjarvis", "a.apk", published = "2026-12-01T00:00:00Z"),
                release("android-v2.6.10-heyjarvis", "b.apk", published = "2026-01-01T00:00:00Z"),
            )
        assertEquals("android-v2.6.10-heyjarvis", pick(shuffled, UpdatePlatform.ANDROID))
    }

    @Test
    fun `drafts prereleases and releases without an installer are skipped`() {
        val noisy =
            list(
                release("android-v9.0.0-heyjarvis", "a.apk", draft = true),
                release("android-v8.0.0-heyjarvis", "a.apk", prerelease = true),
                release("android-v7.0.0-heyjarvis", "notes.txt"),
                release("android-v2.6.57-heyjarvis", "a.apk"),
            )
        assertEquals("android-v2.6.57-heyjarvis", pick(noisy, UpdatePlatform.ANDROID))
        assertNull(pick(noisy, UpdatePlatform.WINDOWS))
    }

    @Test
    fun `a platform with no release gets null instead of the other platform's file`() {
        assertNull(pick(list(release("pc-v2.6.58-heyjarvis", "x-Windows-x64.zip")), UpdatePlatform.ANDROID))
        assertNull(pick(list(release("android-v2.6.57-heyjarvis", "a.apk")), UpdatePlatform.WINDOWS))
        assertNull(pick(list(), UpdatePlatform.ANDROID))
    }

    @Test
    fun `platform tagged releases are compared by their version`() {
        assertTrue(isNewerRelease(current = "2.6.57", tag = "pc-v2.6.58-heyjarvis"))
        assertTrue(isNewerRelease(current = "2.6.52", tag = "android-v2.6.57-heyjarvis"))
        assertFalse(isNewerRelease(current = "2.6.58", tag = "pc-v2.6.58-heyjarvis"))
        assertFalse(isNewerRelease(current = "2.6.59", tag = "android-v2.6.57-heyjarvis"))
        assertTrue(isNewerRelease(current = "2.6.9", tag = "android-v2.6.10-heyjarvis"))
        // Existing plain tags still behave.
        assertTrue(isNewerRelease(current = "2.2.0", tag = "v2.3.0"))
        assertFalse(isNewerRelease(current = "2.3.0", tag = "v2.3.0"))
    }

    @Test
    fun `single latest endpoint release is accepted for Windows exe and rejected for Android apk`() {
        val pcLatest = list(release("pc-v2.6.67-heyjarvis", "SimpMusic-HeyJarvis-v2.6.67-Setup.exe"))
        val androidLatest = list(release("android-v2.6.67-heyjarvis", "SimpMusic-HeyJarvis-v2.6.67-arm64-release.apk"))
        assertEquals("pc-v2.6.67-heyjarvis", pick(pcLatest, UpdatePlatform.WINDOWS))
        assertNull(pick(androidLatest, UpdatePlatform.WINDOWS))
    }

    @Test
    fun `selectNewestAndroidTag picks highest semantic version and ignores non-android refs`() {
        val refs =
            Json.parseToJsonElement(
                """[
                    {"ref":"refs/tags/android-v2.6.9-heyjarvis"},
                    {"ref":"refs/tags/android-v2.6.68-heyjarvis"},
                    {"ref":"refs/tags/android-v2.6.10-heyjarvis"},
                    {"ref":"refs/tags/pc-v9.9.9-heyjarvis"}
                ]""",
            ).jsonArray
        assertEquals("android-v2.6.68-heyjarvis", selectNewestAndroidTag(refs))
        assertNull(selectNewestAndroidTag(Json.parseToJsonElement("[]").jsonArray))
    }

    @Test
    fun `releases atom parser separates PC and Android tags and builds direct zero-rate-limit URLs`() {
        val atom =
            """
            <feed>
              <entry><link href="https://github.com/hreyner7-collab/SimpMusic-HeyJarvis/releases/tag/pc-v2.6.71-heyjarvis"/></entry>
              <entry><link href="https://github.com/hreyner7-collab/SimpMusic-HeyJarvis/releases/tag/android-v2.6.70-heyjarvis"/></entry>
              <entry><link href="https://github.com/hreyner7-collab/SimpMusic-HeyJarvis/releases/tag/android-v2.6.71-heyjarvis"/></entry>
              <entry><link href="https://github.com/hreyner7-collab/SimpMusic-HeyJarvis/releases/tag/pc-v2.6.68-heyjarvis"/></entry>
            </feed>
            """.trimIndent()
        val pcTag = selectPlatformTagFromReleasesAtom(atom, UpdatePlatform.WINDOWS)
        val androidTag = selectPlatformTagFromReleasesAtom(atom, UpdatePlatform.ANDROID)
        assertEquals("pc-v2.6.71-heyjarvis", pcTag)
        assertEquals("android-v2.6.71-heyjarvis", androidTag)
        assertEquals(
            "https://github.com/hreyner7-collab/SimpMusic-HeyJarvis/releases/download/pc-v2.6.71-heyjarvis/SimpMusic-HeyJarvis-v2.6.71-Setup.exe",
            buildDirectAssetForTag(pcTag!!, UpdatePlatform.WINDOWS)?.downloadUrl,
        )
        assertEquals(
            "https://github.com/hreyner7-collab/SimpMusic-HeyJarvis/releases/download/android-v2.6.71-heyjarvis/SimpMusic-HeyJarvis-v2.6.71-arm64-release.apk",
            buildDirectAssetForTag(androidTag!!, UpdatePlatform.ANDROID)?.downloadUrl,
        )
    }

    @Test
    fun splitIntoByteRangesCoversFullFileWithoutGapsOrOverlaps() {
        val total = 75L * 1024L * 1024L + 137L
        val ranges = splitIntoByteRanges(total, maxChunks = 8)
        assertEquals(8, ranges.size)
        assertEquals(0L, ranges.first().start)
        assertEquals(total - 1L, ranges.last().end)
        for (i in 1 until ranges.size) {
            assertEquals(ranges[i - 1].end + 1L, ranges[i].start)
        }
    }

    @Test
    fun splitIntoByteRangesSkipsSmallFiles() {
        assertEquals(emptyList(), splitIntoByteRanges(512L * 1024L, maxChunks = 8))
        assertEquals(emptyList(), splitIntoByteRanges(10L * 1024L * 1024L, maxChunks = 1))
    }
}
