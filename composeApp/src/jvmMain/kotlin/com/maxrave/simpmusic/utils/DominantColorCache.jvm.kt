package com.maxrave.simpmusic.utils

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO

internal actual fun createDominantColorHttpClient(): HttpClient =
    HttpClient(CIO) {
        engine {
            maxConnectionsCount = 32
            requestTimeout = 15_000
        }
    }

internal actual fun dominantColorMaxCacheEntries(): Int = 128
