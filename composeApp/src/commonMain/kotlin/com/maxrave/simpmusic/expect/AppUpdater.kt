package com.maxrave.simpmusic.expect

import com.maxrave.domain.data.model.update.UpdateData
import com.maxrave.simpmusic.utils.compareVersions
import com.maxrave.simpmusic.utils.releaseVersionOf
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

internal data class ByteRange(
    val start: Long,
    val end: Long,
)

/**
 * Splits [totalBytes] into up to [maxChunks] contiguous inclusive byte ranges for parallel HTTP Range downloads.
 * Returns empty when the file is too small to benefit from parallel streams.
 */
internal fun splitIntoByteRanges(
    totalBytes: Long,
    maxChunks: Int,
    minChunkBytes: Long = 1L * 1024L * 1024L,
): List<ByteRange> {
    if (totalBytes < minChunkBytes * 2L || maxChunks <= 1) return emptyList()
    val chunks = maxChunks.coerceAtMost((totalBytes / minChunkBytes).toInt().coerceAtLeast(1))
    if (chunks <= 1) return emptyList()
    val chunkSize = totalBytes / chunks
    return List(chunks) { idx ->
        val start = idx * chunkSize
        val end = if (idx == chunks - 1) totalBytes - 1L else start + chunkSize - 1L
        ByteRange(start = start, end = end)
    }
}

sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data class Downloading(val progressPercent: Int, val statusText: String) : AppUpdateState
    data class Installing(val statusText: String) : AppUpdateState
    data class UpToDate(val version: String) : AppUpdateState
    data class Error(val message: String) : AppUpdateState
}

const val UPDATE_REPO_LATEST_API =
    "https://api.github.com/repos/hreyner7-collab/SimpMusic-HeyJarvis/releases/latest"

/** Android and PC publish separate releases, so the updater reads the list and picks its own platform's. */
const val UPDATE_REPO_RELEASES_API =
    "https://api.github.com/repos/hreyner7-collab/SimpMusic-HeyJarvis/releases?per_page=30"

/** Git refs + tag lookup update in 0 seconds on GitHub (unlike the cached `/releases` list). */
const val UPDATE_REPO_ANDROID_TAGS_API =
    "https://api.github.com/repos/hreyner7-collab/SimpMusic-HeyJarvis/git/matching-refs/tags/android-v"

const val UPDATE_REPO_RELEASE_BY_TAG_API_PREFIX =
    "https://api.github.com/repos/hreyner7-collab/SimpMusic-HeyJarvis/releases/tags/"

/**
 * GitHub web Atom feed + direct release downloads have ZERO `api.github.com` 60-req/hr IP rate
 * limit (preventing HTTP 403) and update in 0 seconds on publish for both PC and Android.
 */
const val UPDATE_REPO_RELEASES_ATOM =
    "https://github.com/hreyner7-collab/SimpMusic-HeyJarvis/releases.atom"

const val UPDATE_REPO_WEB_DOWNLOAD_PREFIX =
    "https://github.com/hreyner7-collab/SimpMusic-HeyJarvis/releases/download/"

internal data class ResolvedReleaseAsset(
    val tagName: String,
    val downloadUrl: String,
    val assetName: String,
)

private val ATOM_TAG_LINK_REGEX = Regex("""releases/tag/([^"<\s]+)""")

internal fun selectPlatformTagFromReleasesAtom(
    atomXml: String,
    platform: UpdatePlatform,
): String? {
    val prefix =
        when (platform) {
            UpdatePlatform.WINDOWS -> "pc-v"
            UpdatePlatform.ANDROID -> "android-v"
        }
    return ATOM_TAG_LINK_REGEX
        .findAll(atomXml)
        .map { it.groupValues[1].trim() }
        .filter { it.startsWith(prefix, ignoreCase = true) }
        .distinct()
        .maxWithOrNull { a, b -> compareVersions(releaseVersionOf(a), releaseVersionOf(b)) }
}

internal fun buildDirectAssetForTag(
    tagName: String,
    platform: UpdatePlatform,
): ResolvedReleaseAsset? {
    val ver = releaseVersionOf(tagName)
    if (ver.isBlank()) return null
    val assetName =
        when (platform) {
            UpdatePlatform.WINDOWS -> "SimpMusic-HeyJarvis-v$ver-Setup.exe"
            UpdatePlatform.ANDROID -> "SimpMusic-HeyJarvis-v$ver-arm64-release.apk"
        }
    return ResolvedReleaseAsset(
        tagName = tagName,
        downloadUrl = "$UPDATE_REPO_WEB_DOWNLOAD_PREFIX$tagName/$assetName",
        assetName = assetName,
    )
}

internal fun selectNewestAndroidTag(refs: JsonArray): String? =
    refs
        .mapNotNull { (it as? JsonObject)?.get("ref")?.jsonPrimitive?.contentOrNull }
        .filter { it.startsWith("refs/tags/") }
        .map { it.removePrefix("refs/tags/") }
        .filter { it.startsWith("android-") }
        .maxWithOrNull { a, b -> compareVersions(releaseVersionOf(a), releaseVersionOf(b)) }

enum class UpdatePlatform { ANDROID, WINDOWS }

/**
 * The newest published release that carries a file this platform can install: an `.apk` for Android, an
 * `.exe` or a "Windows" `.zip` for PC. Decided by the files, not by which release GitHub marks "Latest",
 * so an Android-only release can never be offered to the PC app (or the other way round) and neither
 * platform's release hides the other's. Releases tagged for the other platform are skipped outright.
 */
internal fun selectPlatformRelease(
    releases: JsonArray,
    platform: UpdatePlatform,
): JsonObject? {
    fun JsonObject.tag() = this["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty()

    fun JsonObject.isHidden() =
        this["draft"]?.jsonPrimitive?.booleanOrNull == true || this["prerelease"]?.jsonPrimitive?.booleanOrNull == true

    fun JsonObject.assetNames() =
        this["assets"]
            ?.jsonArray
            ?.mapNotNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull }
            .orEmpty()

    return releases
        .mapNotNull { it as? JsonObject }
        .filter { !it.isHidden() }
        .filter { release ->
            val tag = release.tag()
            val names = release.assetNames()
            when (platform) {
                UpdatePlatform.ANDROID -> !tag.startsWith("pc-") && names.any { it.endsWith(".apk", ignoreCase = true) }
                UpdatePlatform.WINDOWS ->
                    !tag.startsWith("android-") &&
                        names.any {
                            it.endsWith(".exe", ignoreCase = true) ||
                                (it.endsWith(".zip", ignoreCase = true) && it.contains("windows", ignoreCase = true))
                        }
            }
        }.maxWithOrNull(
            Comparator { a, b ->
                val byVersion = compareVersions(releaseVersionOf(a.tag()), releaseVersionOf(b.tag()))
                if (byVersion != 0) {
                    byVersion
                } else {
                    a["published_at"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        .compareTo(b["published_at"]?.jsonPrimitive?.contentOrNull.orEmpty())
                }
            },
        )
}

internal fun JsonObject.toUpdateData(): UpdateData =
    UpdateData(
        tagName = this["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        releaseTime = this["published_at"]?.jsonPrimitive?.contentOrNull.orEmpty(),
        body = this["body"]?.jsonPrimitive?.contentOrNull.orEmpty(),
    )

expect object AppUpdater {
    val state: StateFlow<AppUpdateState>
    fun startUpdate(tagName: String? = null)
    fun resetState()

    /** This platform's newest release, or null when there is none or GitHub cannot be reached. */
    suspend fun latestRelease(): UpdateData?
}
