package com.maxrave.simpmusic

import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.maxrave.common.Config
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.StreamRepository
import com.maxrave.simpmusic.expect.ui.IOS_SAFARI_LOGIN_UA
import com.maxrave.simpmusic.expect.ui.IosWebViewCookieCache
import com.maxrave.simpmusic.expect.ui.createWebViewCookieManager
import com.maxrave.simpmusic.expect.ui.isLyricsBlurSupported
import com.maxrave.simpmusic.utils.PerformanceRuntime
import com.maxrave.simpmusic.utils.detectHardwareProfile
import com.maxrave.simpmusic.viewModel.AlbumViewModel
import com.maxrave.simpmusic.viewModel.AnalyticsViewModel
import com.maxrave.simpmusic.viewModel.ArtistViewModel
import com.maxrave.simpmusic.viewModel.AutoEqViewModel
import com.maxrave.simpmusic.viewModel.BrowseViewModel
import com.maxrave.simpmusic.viewModel.CommentsViewModel
import com.maxrave.simpmusic.viewModel.HomeViewModel
import com.maxrave.simpmusic.viewModel.LibraryDynamicPlaylistViewModel
import com.maxrave.simpmusic.viewModel.LibraryViewModel
import com.maxrave.simpmusic.viewModel.ListenTogetherSettingsViewModel
import com.maxrave.simpmusic.viewModel.ListenTogetherViewModel
import com.maxrave.simpmusic.viewModel.LocalPlaylistViewModel
import com.maxrave.simpmusic.viewModel.LogInViewModel
import com.maxrave.simpmusic.viewModel.MoodViewModel
import com.maxrave.simpmusic.viewModel.MoreAlbumsViewModel
import com.maxrave.simpmusic.viewModel.NotificationViewModel
import com.maxrave.simpmusic.viewModel.NowPlayingBottomSheetViewModel
import com.maxrave.simpmusic.viewModel.PlaylistViewModel
import com.maxrave.simpmusic.viewModel.PodcastViewModel
import com.maxrave.simpmusic.viewModel.SearchViewModel
import com.maxrave.simpmusic.viewModel.SettingsViewModel
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.maxrave.simpmusic.viewModel.SongSelectionViewModel
import com.maxrave.simpmusic.viewModel.SpotifyOwnAppViewModel
import com.maxrave.simpmusic.viewModel.TasteViewModel
import com.maxrave.simpmusic.viewModel.WrappedViewModel
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.readValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.mp.KoinPlatform
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.pause
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSError
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebsiteDataStore
import platform.darwin.NSObject
import kotlin.time.TimeSource

@OptIn(ExperimentalForeignApi::class)
private suspend fun probeLoginWebView(
    label: String,
    url: String,
): Pair<Boolean, String> =
    withContext(Dispatchers.Main) {
        val done = CompletableDeferred<Pair<Boolean, String>>()
        val config =
            WKWebViewConfiguration().apply {
                websiteDataStore = WKWebsiteDataStore.defaultDataStore()
                defaultWebpagePreferences.allowsContentJavaScript = true
            }
        val wv =
            WKWebView(
                frame = CGRectMake(0.0, 0.0, 390.0, 844.0),
                configuration = config,
            ).apply {
                customUserAgent = IOS_SAFARI_LOGIN_UA
            }
        val delegate =
            object : NSObject(), WKNavigationDelegateProtocol {
                override fun webView(
                    webView: WKWebView,
                    didFinishNavigation: WKNavigation?,
                ) {
                    val finalUrl = webView.URL?.absoluteString.orEmpty()
                    val title = webView.title.orEmpty()
                    webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { cookies ->
                        IosWebViewCookieCache.updateFromNsCookies(cookies)
                        val cookieCount = IosWebViewCookieCache.count()
                        val hostCookie = createWebViewCookieManager().getCookie(finalUrl)
                        val blocked =
                            finalUrl.contains("disallowed_useragent", ignoreCase = true) ||
                                title.contains("403", ignoreCase = true) ||
                                title.contains("disallowed_useragent", ignoreCase = true)
                        if (blocked) {
                            done.complete(false to "$label blocked by disallowed_useragent/403 (url=$finalUrl title=$title)")
                        } else if (finalUrl.startsWith("https://")) {
                            done.complete(
                                true to
                                    "$label loaded url=$finalUrl title='$title' storeCookies=$cookieCount hostCookieLen=${hostCookie.length}",
                            )
                        } else {
                            done.complete(false to "$label unexpected url=$finalUrl")
                        }
                    }
                }

                @ObjCSignatureOverride
                override fun webView(
                    webView: WKWebView,
                    didFailProvisionalNavigation: WKNavigation?,
                    withError: NSError,
                ) {
                    if (withError.code != -999L) {
                        done.complete(false to "$label provisional error ${withError.code}: ${withError.localizedDescription}")
                    }
                }

                @ObjCSignatureOverride
                override fun webView(
                    webView: WKWebView,
                    didFailNavigation: WKNavigation?,
                    withError: NSError,
                ) {
                    if (withError.code != -999L) {
                        done.complete(false to "$label navigation error ${withError.code}: ${withError.localizedDescription}")
                    }
                }
            }
        wv.navigationDelegate = delegate
        val nsUrl = NSURL.URLWithString(url)
        if (nsUrl == null) {
            return@withContext false to "$label invalid url=$url"
        }
        wv.loadRequest(NSURLRequest.requestWithURL(nsUrl))
        val res =
            withTimeoutOrNull(18_000L) {
                done.await()
            } ?: (false to "$label timed out after 18s (url=${wv.URL?.absoluteString})")
        wv.stopLoading()
        wv.navigationDelegate = null
        // Keep delegate alive until after await completes.
        if (delegate.hashCode() == 0) println("")
        res
    }

/**
 * Automated Simulator verification harness. Only activates when launched with `--sim-audit`
 * from CI/xcrun simctl; never runs for normal users on physical iPhones.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun maybeRunSimulatorSelfAudit() {
    val args = NSProcessInfo.processInfo.arguments
    val enabled = args.any { it.toString() == "--sim-audit" }
    if (!enabled) return

    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        delay(1_500L)
        val failures = mutableListOf<String>()
        val clock = TimeSource.Monotonic
        println("SIM_AUDIT: === STARTING AUTOMATED iOS AUDIT ===")

        // 1. Hardware & performance profile check
        val hw = detectHardwareProfile()
        val perf = PerformanceRuntime.current
        println(
            "SIM_AUDIT: [HARDWARE] ram=${hw.totalRamMb}MB cores=${hw.cpuCores} " +
                "lowEnd=${hw.isLowEndHardware} blur=${perf.enableBlur} " +
                "lyricsBlur=${isLyricsBlurSupported()} reduceAnim=${perf.reduceAnimations}",
        )

        // 2. Koin graph check across ALL active iOS ViewModels (26 ViewModels)
        val koin = KoinPlatform.getKoin()
        val vmChecks: List<Pair<String, () -> Any>> =
            listOf(
                "SharedViewModel" to { koin.get<SharedViewModel>() },
                "HomeViewModel" to { koin.get<HomeViewModel>() },
                "SearchViewModel" to { koin.get<SearchViewModel>() },
                "LibraryViewModel" to { koin.get<LibraryViewModel>() },
                "SettingsViewModel" to { koin.get<SettingsViewModel>() },
                "LogInViewModel" to { koin.get<LogInViewModel>() },
                "SpotifyOwnAppViewModel" to { koin.get<SpotifyOwnAppViewModel>() },
                "AutoEqViewModel" to { koin.get<AutoEqViewModel>() },
                "AlbumViewModel" to { koin.get<AlbumViewModel>() },
                "ArtistViewModel" to { koin.get<ArtistViewModel>() },
                "PlaylistViewModel" to { koin.get<PlaylistViewModel>() },
                "LocalPlaylistViewModel" to { koin.get<LocalPlaylistViewModel>() },
                "LibraryDynamicPlaylistViewModel" to { koin.get<LibraryDynamicPlaylistViewModel>() },
                "NowPlayingBottomSheetViewModel" to { koin.get<NowPlayingBottomSheetViewModel>() },
                "SongSelectionViewModel" to { koin.get<SongSelectionViewModel>() },
                "PodcastViewModel" to { koin.get<PodcastViewModel>() },
                "MoreAlbumsViewModel" to { koin.get<MoreAlbumsViewModel>() },
                "MoodViewModel" to { koin.get<MoodViewModel>() },
                "BrowseViewModel" to { koin.get<BrowseViewModel>() },
                "NotificationViewModel" to { koin.get<NotificationViewModel>() },
                "AnalyticsViewModel" to { koin.get<AnalyticsViewModel>() },
                "WrappedViewModel" to { koin.get<WrappedViewModel>() },
                "TasteViewModel" to { koin.get<TasteViewModel>() },
                "CommentsViewModel" to { koin.get<CommentsViewModel>() },
                "ListenTogetherViewModel" to { koin.get<ListenTogetherViewModel>() },
                "ListenTogetherSettingsViewModel" to { koin.get<ListenTogetherSettingsViewModel>() },
            )
        var vmPassed = 0
        val vmMark = clock.markNow()
        for ((name, resolver) in vmChecks) {
            val res = runCatching { resolver() }
            if (res.isSuccess) {
                vmPassed++
            } else {
                val err = res.exceptionOrNull()?.message ?: res.exceptionOrNull().toString()
                println("SIM_AUDIT: [FAIL] Koin ViewModel $name: $err")
                failures.add("Koin:$name:$err")
            }
        }
        println("SIM_AUDIT: [KOIN] $vmPassed/${vmChecks.size} ViewModels resolved in ${vmMark.elapsedNow().inWholeMilliseconds}ms")

        // 3. Real WKWebView YouTube Login load + Mobile Safari UA + CookieStore check
        val ytLoginMark = clock.markNow()
        val (ytOk, ytDetail) = probeLoginWebView("YouTubeLogin", Config.LOG_IN_URL)
        if (ytOk) {
            println("SIM_AUDIT: [PASS] $ytDetail in ${ytLoginMark.elapsedNow().inWholeMilliseconds}ms")
        } else {
            println("SIM_AUDIT: [FAIL] $ytDetail in ${ytLoginMark.elapsedNow().inWholeMilliseconds}ms")
            failures.add("YouTubeWebView:$ytDetail")
        }

        // 4. Real WKWebView Spotify Login load + CookieStore check
        val spLoginMark = clock.markNow()
        val (spOk, spDetail) = probeLoginWebView("SpotifyLogin", Config.SPOTIFY_LOG_IN_URL)
        if (spOk) {
            println("SIM_AUDIT: [PASS] $spDetail in ${spLoginMark.elapsedNow().inWholeMilliseconds}ms")
        } else {
            println("SIM_AUDIT: [FAIL] $spDetail in ${spLoginMark.elapsedNow().inWholeMilliseconds}ms")
            failures.add("SpotifyWebView:$spDetail")
        }

        // 5. Spotify cookie parsing with '=' inside value (must not crash or truncate!)
        val dataStore = koin.get<DataStoreManager>()
        val parseCheck =
            runCatching {
                val loginVm = koin.get<LogInViewModel>()
                val job = loginVm.saveSpotifySpdc("foo=a=b; sp_dc=AQD_test_val==; bad_segment; sp_key=xyz")
                job.join()
                val stored = dataStore.spdc.firstOrNull().orEmpty()
                // Clean up synthetic test token right after verifying
                dataStore.setSpdc("")
                stored == "AQD_test_val=="
            }
        if (parseCheck.getOrDefault(false)) {
            println("SIM_AUDIT: [PASS] Spotify sp_dc cookie parser handles '=' values safely")
        } else {
            val err = parseCheck.exceptionOrNull()?.toString() ?: "mismatch"
            println("SIM_AUDIT: [FAIL] Spotify sp_dc cookie parser failed: $err")
            failures.add("SpotifyCookieParser:$err")
        }

        // 6. Coil3 Darwin image load check
        val imgMark = clock.markNow()
        val imgResult =
            runCatching {
                val loader = SingletonImageLoader.get(PlatformContext.INSTANCE)
                val req =
                    ImageRequest
                        .Builder(PlatformContext.INSTANCE)
                        .data("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg")
                        .build()
                loader.execute(req)
            }
        val imgVal = imgResult.getOrNull()
        if (imgVal is SuccessResult && imgVal.image.width > 0 && imgVal.image.height > 0) {
            println(
                "SIM_AUDIT: [PASS] Coil3 Darwin artwork decode ${imgVal.image.width}x${imgVal.image.height} " +
                    "in ${imgMark.elapsedNow().inWholeMilliseconds}ms",
            )
        } else {
            val err = imgResult.exceptionOrNull()?.toString() ?: imgVal?.toString() ?: "null"
            println("SIM_AUDIT: [FAIL] Coil3 artwork decode failed in ${imgMark.elapsedNow().inWholeMilliseconds}ms: $err")
            failures.add("CoilArtwork:$err")
        }

        // 7. Stream resolution + AVPlayer ReadyToPlay check
        val streamMark = clock.markNow()
        val testVideoId = "dQw4w9WgXcQ"
        val songRepo = koin.get<SongRepository>()
        val streamRepo = koin.get<StreamRepository>()
        runCatching { koin.get<MediaPlayerHandler>() }.onFailure {
            failures.add("MediaPlayerHandler:$it")
        }

        runCatching {
            songRepo
                .insertSong(
                    SongEntity(
                        videoId = testVideoId,
                        albumId = null,
                        albumName = "Whenever You Need Somebody",
                        artistId = null,
                        artistName = listOf("Rick Astley"),
                        duration = "3:33",
                        durationSeconds = 213,
                        isAvailable = true,
                        isExplicit = false,
                        likeStatus = "INDIFFERENT",
                        thumbnails = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
                        title = "Never Gonna Give You Up",
                        videoType = "SONG",
                        category = "Song",
                        resultType = "Song",
                        liked = false,
                    ),
                ).lastOrNull()
        }

        val resolvedUrl =
            withTimeoutOrNull(20_000L) {
                runCatching {
                    streamRepo
                        .getStream(
                            dataStoreManager = dataStore,
                            videoId = testVideoId,
                            isDownloading = false,
                            isVideo = false,
                            muxed = false,
                        ).firstOrNull { !it.isNullOrBlank() }
                }.onFailure { err ->
                    println("SIM_AUDIT: [FAIL] getStream threw: $err")
                }.getOrNull()
            }

        if (resolvedUrl.isNullOrBlank()) {
            println("SIM_AUDIT: [FAIL] Stream resolution returned null after ${streamMark.elapsedNow().inWholeMilliseconds}ms")
            failures.add("StreamResolve:null")
        } else {
            val host = NSURL.URLWithString(resolvedUrl)?.host ?: "unknown"
            println("SIM_AUDIT: [PASS] Stream resolved via $host in ${streamMark.elapsedNow().inWholeMilliseconds}ms")

            val avMark = clock.markNow()
            val avStatus =
                withContext(Dispatchers.Main) {
                    val nsUrl = NSURL.URLWithString(resolvedUrl)
                    if (nsUrl == null) {
                        "invalid_url"
                    } else {
                        val item =
                            if (host.contains("googlevideo.com", ignoreCase = true)) {
                                val asset =
                                    AVURLAsset.URLAssetWithURL(
                                        URL = nsUrl,
                                        options =
                                            mapOf(
                                                "AVURLAssetHTTPHeaderFieldsKey" to
                                                    mapOf(
                                                        "User-Agent" to
                                                            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36",
                                                    ),
                                            ),
                                    )
                                AVPlayerItem.playerItemWithAsset(asset)
                            } else {
                                AVPlayerItem.playerItemWithURL(nsUrl)
                            }
                        val probePlayer = AVPlayer()
                        probePlayer.replaceCurrentItemWithPlayerItem(item)
                        var waited = 0
                        while (waited < 10_000 &&
                            item.status != AVPlayerItemStatusReadyToPlay &&
                            item.status != AVPlayerItemStatusFailed
                        ) {
                            delay(200L)
                            waited += 200
                        }
                        val statusStr =
                            when (item.status) {
                                AVPlayerItemStatusReadyToPlay -> "READY_TO_PLAY"
                                AVPlayerItemStatusFailed -> "FAILED:${item.error?.localizedDescription}"
                                else -> "TIMEOUT(status=${item.status})"
                            }
                        probePlayer.pause()
                        probePlayer.replaceCurrentItemWithPlayerItem(null)
                        statusStr
                    }
                }
            if (avStatus == "READY_TO_PLAY") {
                println("SIM_AUDIT: [PASS] AVPlayer reached READY_TO_PLAY in ${avMark.elapsedNow().inWholeMilliseconds}ms")
            } else {
                println("SIM_AUDIT: [FAIL] AVPlayer status=$avStatus after ${avMark.elapsedNow().inWholeMilliseconds}ms")
                failures.add("AVPlayer:$avStatus")
            }
        }

        if (failures.isEmpty()) {
            println("SIM_AUDIT_SUMMARY: PASS")
        } else {
            println("SIM_AUDIT_SUMMARY: FAIL (${failures.joinToString("; ")})")
        }
    }
}
