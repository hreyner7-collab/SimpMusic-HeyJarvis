package com.maxrave.simpmusic

import androidx.compose.runtime.remember
import androidx.compose.ui.window.ComposeUIViewController
import coil3.ImageLoader
import coil3.compose.setSingletonImageLoaderFactory
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.crossfade
import coil3.size.Precision
import com.eygraber.uri.Uri
import com.maxrave.common.AppIdentity
import com.maxrave.common.Config
import com.maxrave.data.di.loader.loadAllModules
import com.maxrave.domain.data.model.intent.GenericIntent
import com.maxrave.domain.repository.CacheRepository
import com.maxrave.simpmusic.di.viewModelModule
import com.maxrave.simpmusic.utils.PerformanceRuntime
import com.maxrave.simpmusic.utils.VersionManager
import com.maxrave.simpmusic.utils.detectHardwareProfile
import com.maxrave.simpmusic.viewModel.SharedViewModel
import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okio.Path.Companion.toPath
import org.koin.core.context.startKoin
import org.koin.core.qualifier.named
import org.koin.dsl.module
import org.koin.mp.KoinPlatform
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

private var koinStarted = false

/**
 * Bindings that Android (media3) and Desktop (media-jvm) provide from their own player modules but
 * which iOS has no equivalent module for: the service coroutine scope and the player cache.
 * They must be registered BEFORE `loadAllModules`, because the repository module's
 * `createdAtStart` singletons resolve them as soon as it is loaded.
 */
private val iosPlatformModule =
    module {
        single<CoroutineScope>(qualifier = named(Config.SERVICE_SCOPE)) {
            CoroutineScope(SupervisorJob() + Dispatchers.Default)
        }
        single<CacheRepository> {
            object : CacheRepository {
                override suspend fun getCacheSize(cacheName: String): Long = 0L

                override fun clearCache(cacheName: String) {}

                override suspend fun getAllCacheKeys(cacheName: String): List<String> = emptyList()

                override suspend fun getFullyCachedSongIds(): List<String> = emptyList()

                override suspend fun removeCachedSong(videoId: String) {}
            }
        }
    }

fun MainViewController() =
    ComposeUIViewController {
        if (!koinStarted) {
            koinStarted = true
            VersionManager.initialize()
            startKoin {
                modules(iosPlatformModule, viewModelModule)
            }
            runCatching {
                loadAllModules(
                    AppIdentity(
                        applicationId = "com.maxrave.simpmusic",
                        versionName = "2.6.86",
                        platform = "iOS",
                    ),
                )
            }.onFailure { println("SimpMusic iOS: loadAllModules failed: $it\n${it.stackTraceToString()}") }
            maybeRunSimulatorSelfAudit()
        }
        // Force Coil3 onto Apple's native Darwin (NSURLSession) engine instead of Ktor CIO
        // (which fails TLS image requests on iOS) and tier memory/disk caches tightly for
        // older 2–4 GB RAM iPhones (iPhone 8 / XR / 11 / SE2) to prevent Jetsam OOM & GC jank.
        val hardware = remember { detectHardwareProfile() }
        val perfSettings = remember { PerformanceRuntime.current }
        setSingletonImageLoaderFactory { context ->
            val cachesDir =
                (
                    NSSearchPathForDirectoriesInDomains(
                        NSCachesDirectory,
                        NSUserDomainMask,
                        true,
                    ).firstOrNull() as? String
                ) ?: "/tmp"
            val diskCachePath = "$cachesDir/simpmusic_image_cache".toPath()
            val memoryMaxBytes =
                when {
                    hardware.totalRamMb <= 3072L -> 20L * 1024 * 1024
                    hardware.isLowEndHardware -> 32L * 1024 * 1024
                    else -> 64L * 1024 * 1024
                }
            val diskMaxBytes =
                when {
                    hardware.totalRamMb <= 3072L -> 50L * 1024 * 1024
                    hardware.isLowEndHardware -> 80L * 1024 * 1024
                    else -> 100L * 1024 * 1024
                }
            ImageLoader
                .Builder(context)
                .components {
                    add(
                        KtorNetworkFetcherFactory(
                            httpClient = {
                                HttpClient(Darwin) {
                                    engine {
                                        configureRequest {
                                            setAllowsCellularAccess(true)
                                        }
                                    }
                                }
                            },
                        ),
                    )
                }.memoryCache {
                    MemoryCache
                        .Builder()
                        .maxSizeBytes(memoryMaxBytes)
                        .build()
                }.diskCachePolicy(CachePolicy.ENABLED)
                .networkCachePolicy(CachePolicy.ENABLED)
                .diskCache {
                    DiskCache
                        .Builder()
                        .directory(diskCachePath)
                        .maxSizeBytes(diskMaxBytes)
                        .build()
                }.precision(Precision.INEXACT)
                .crossfade(!perfSettings.reduceAnimations)
                .build()
        }
        App()
    }

/**
 * Called by SwiftUI `.onOpenURL` when iOS returns to SimpMusic via a custom URL scheme
 * (`simpmusic://spotify-auth`, `simpmusic://discord-auth`, `wordbyword://lastfm-auth`,
 * or `simpmusic://watch?v=...`).
 */
fun handleIncomingUrl(url: String) {
    if (url.isBlank()) return
    runCatching {
        val parsed = Uri.parse(url)
        val sharedVm = KoinPlatform.getKoin().get<SharedViewModel>()
        sharedVm.setIntent(GenericIntent(action = "VIEW", data = parsed))
    }.onFailure { err ->
        println("SimpMusic iOS: handleIncomingUrl failed for $url: $err")
    }
}
