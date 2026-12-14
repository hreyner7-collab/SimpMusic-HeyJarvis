package com.maxrave.simpmusic.utils

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin

internal actual fun createDominantColorHttpClient(): HttpClient =
    HttpClient(Darwin) {
        engine {
            configureRequest {
                setAllowsCellularAccess(true)
            }
        }
    }

internal actual fun dominantColorMaxCacheEntries(): Int = 24
