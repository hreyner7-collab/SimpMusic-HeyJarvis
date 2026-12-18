package com.maxrave.simpmusic.utils

import androidx.compose.ui.graphics.Color
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.readRawBytes
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal expect fun createDominantColorHttpClient(): HttpClient

internal expect fun dominantColorMaxCacheEntries(): Int

/**
 * Shared HTTP client + bounded in-memory caches so composables (HomeScreen, BrowseScreen,
 * MixForYouScreen, WrappedScreen, ShareTasteSheet, AmbientThemeGlow) don't allocate and tear
 * down separate connection pools on every recomposition or screen visit.
 */
object DominantColorCache {
    private val maxEntries: Int by lazy { dominantColorMaxCacheEntries() }

    val httpClient: HttpClient by lazy {
        createDominantColorHttpClient()
    }

    private val mutex = Mutex()
    private val byteCache = LinkedHashMap<String, ByteArray>()
    private val colorCache = LinkedHashMap<String, Color>()

    suspend fun getBytes(url: String): ByteArray? {
        if (url.isBlank()) return null
        mutex.withLock {
            byteCache[url]?.let { return it }
        }
        val fetched =
            runCatching {
                httpClient.get(url).readRawBytes()
            }.getOrNull() ?: return null
        // Skip caching oversized images to avoid retaining megabytes in heap; dominant color only needs small thumbnails.
        if (fetched.size <= 128 * 1024) {
            mutex.withLock {
                if (byteCache.size >= maxEntries) {
                    val oldestKey = byteCache.entries.firstOrNull()?.key
                    if (oldestKey != null) byteCache.remove(oldestKey)
                }
                byteCache[url] = fetched
            }
        }
        return fetched
    }

    suspend fun getColor(url: String): Color? =
        mutex.withLock {
            colorCache[url]
        }

    suspend fun putColor(
        url: String,
        color: Color,
    ) {
        if (url.isBlank()) return
        mutex.withLock {
            if (colorCache.size >= maxEntries) {
                val oldestKey = colorCache.entries.firstOrNull()?.key
                if (oldestKey != null) colorCache.remove(oldestKey)
            }
            colorCache[url] = color
        }
    }
}
