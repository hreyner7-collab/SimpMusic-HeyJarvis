package com.maxrave.simpmusic

import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import com.maxrave.common.Config
import com.maxrave.data.runIosSpotifyAuthSelfAudit
import com.maxrave.domain.data.entities.SongEntity
import com.maxrave.domain.data.model.browse.album.Track
import com.maxrave.domain.data.model.searchResult.songs.Album
import com.maxrave.domain.data.model.searchResult.songs.Artist
import com.maxrave.domain.data.model.searchResult.songs.Thumbnail
import com.maxrave.domain.data.player.GenericPlaybackParameters
import com.maxrave.domain.manager.DataStoreManager
import com.maxrave.domain.mediaservice.handler.MediaPlayerHandler
import com.maxrave.domain.mediaservice.handler.PlayerEvent
import com.maxrave.domain.mediaservice.handler.PlaylistType
import com.maxrave.domain.mediaservice.handler.QueueData
import com.maxrave.domain.mediaservice.handler.RepeatState
import com.maxrave.domain.repository.LocalPlaylistRepository
import com.maxrave.domain.repository.SongRepository
import com.maxrave.domain.repository.SpotifyLibraryRepository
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
import platform.MediaPlayer.MPRemoteCommandCenter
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
        if (delegate.hashCode() == 0) println("")
        res
    }

private fun syntheticTrack(
    id: String,
    title: String,
    artist: String,
    durationSec: Int = 200,
): Track =
    Track(
        album = Album(id = "ALB_$id", name = "Audit Album"),
        artists = listOf(Artist(id = "ART_$id", name = artist)),
        duration = "3:20",
        durationSeconds = durationSec,
        isAvailable = true,
        isExplicit = false,
        likeStatus = "INDIFFERENT",
        thumbnails = listOf(Thumbnail(height = 544, url = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", width = 544)),
        title = title,
        videoId = id,
        videoType = "SONG",
        category = "Song",
        feedbackTokens = null,
        resultType = "Song",
        year = "2024",
    )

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
        println("SIM_AUDIT: === STARTING AUTOMATED iOS AUDIT (v2.6.87) ===")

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

        // 5. Spotify cookie parsing (valid sp_dc with '=' AND rejection of empty sp_dc)
        val dataStore = koin.get<DataStoreManager>()
        val parseCheck =
            runCatching {
                val loginVm = koin.get<LogInViewModel>()
                // Empty/missing sp_dc must be rejected without setting spotifyStatus=true
                val emptyJob = loginVm.saveSpotifySpdc("sp_t=abc123; sp_key=xyz")
                emptyJob.join()
                val rejectedEmpty = !loginVm.spotifyStatus.value

                // Valid sp_dc containing '=' must save cleanly and set spotifyStatus=true
                val validJob = loginVm.saveSpotifySpdc("foo=a=b; sp_dc=AQD_test_val==; bad_segment; sp_key=xyz")
                validJob.join()
                val stored = dataStore.spdc.firstOrNull().orEmpty()
                val acceptedValid = loginVm.spotifyStatus.value && stored == "AQD_test_val=="

                // Clean up synthetic test token
                dataStore.setSpdc("")
                rejectedEmpty && acceptedValid
            }
        if (parseCheck.getOrDefault(false)) {
            println("SIM_AUDIT: [PASS] Spotify sp_dc parser handles '=' values & rejects empty sp_dc")
        } else {
            val err = parseCheck.exceptionOrNull()?.toString() ?: "mismatch"
            println("SIM_AUDIT: [FAIL] Spotify sp_dc cookie parser failed: $err")
            failures.add("SpotifyCookieParser:$err")
        }

        // 6. Live iOS Spotify TOTP + ClientToken + ServerTime + /api/token verification
        val spAuthMark = clock.markNow()
        val (spAuthOk, spAuthDetail) = runIosSpotifyAuthSelfAudit()
        if (spAuthOk) {
            println("SIM_AUDIT: [PASS] Spotify iOS Auth Stack: $spAuthDetail in ${spAuthMark.elapsedNow().inWholeMilliseconds}ms")
        } else {
            println("SIM_AUDIT: [FAIL] Spotify iOS Auth Stack: $spAuthDetail in ${spAuthMark.elapsedNow().inWholeMilliseconds}ms")
            failures.add("SpotifyAuthStack:$spAuthDetail")
        }

        // 6b. Live End-to-End Spotify Linkage & Live Progress Bar Test on iOS Simulator
        val spLinkMark = clock.markNow()
        val spLinkCheck =
            runCatching {
                val spRepo = koin.get<SpotifyLibraryRepository>()
                val localPlRepo = koin.get<LocalPlaylistRepository>()
                val progressTicks = mutableListOf<Float>()
                var finalMatched = 0
                var createdPlaylistId: Long? = null
                var finalErr: String? = null
                withTimeoutOrNull(25_000L) {
                    spRepo
                        .importFromLink("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT")
                        .collect { prog ->
                            prog.progressFraction?.let { progressTicks.add(it) }
                            if (prog.isFinished) {
                                finalMatched = prog.matched
                                createdPlaylistId = prog.targetLocalPlaylistId
                                finalErr = prog.errorMessage
                            }
                        }
                }
                val savedId = createdPlaylistId
                if (savedId != null) {
                    // Clean up the synthetic audit playlist from Room
                    runCatching {
                        localPlRepo.deleteLocalPlaylist(savedId, "Audit cleanup").lastOrNull()
                    }
                }
                require(finalErr == null) { "Spotify link import error: $finalErr" }
                require(finalMatched >= 1 && savedId != null) {
                    "Spotify track link failed to match/save (matched=$finalMatched savedId=$savedId)"
                }
                require(progressTicks.isNotEmpty() && progressTicks.last() >= 0.99f) {
                    "Live progress bar did not emit incremental progress ticks: $progressTicks"
                }
                "matched=$finalMatched savedPlaylistId=$savedId progressTicks=${progressTicks.size}"
            }
        if (spLinkCheck.isSuccess) {
            println("SIM_AUDIT: [PASS] Live Spotify Linkage & Progress Bar: ${spLinkCheck.getOrNull()} in ${spLinkMark.elapsedNow().inWholeMilliseconds}ms")
        } else {
            val err = spLinkCheck.exceptionOrNull()?.message ?: spLinkCheck.exceptionOrNull().toString()
            println("SIM_AUDIT: [FAIL] Live Spotify Linkage & Progress Bar: $err in ${spLinkMark.elapsedNow().inWholeMilliseconds}ms")
            failures.add("SpotifyLinkage:$err")
        }

        // 7. Full Playlist Queue, Next/Previous (`>>`/`<<`), PlayNext, Swap, Shuffle, Repeat, Speed, AudioOutputs, SleepTimer & getRelated
        val queueMark = clock.markNow()
        val handler = runCatching { koin.get<MediaPlayerHandler>() }.getOrNull()
        if (handler == null) {
            println("SIM_AUDIT: [FAIL] MediaPlayerHandler resolution failed")
            failures.add("MediaPlayerHandler:null")
        } else {
            val queueAudit =
                runCatching {
                    val tA = syntheticTrack("audit_track_A", "Audit Track A", "Artist One", 180)
                    val tB = syntheticTrack("audit_track_B", "Audit Track B", "Artist Two", 210)
                    val tC = syntheticTrack("audit_track_C", "Audit Track C", "Artist Three", 240)
                    val tD = syntheticTrack("audit_track_D", "Audit Track D", "Artist Four", 195)

                    // A. Playlist click -> full queue hydrated + Next arrow ENABLED!
                    handler.reset()
                    handler.setQueueData(
                        QueueData.Data(
                            listTracks = listOf(tA, tB, tC),
                            firstPlayedTrack = tA,
                            playlistId = "PL_AUDIT_TEST",
                            playlistName = "Audit Playlist",
                            playlistType = PlaylistType.PLAYLIST,
                        ),
                    )
                    handler.loadMediaItem(tA, Config.PLAYLIST_CLICK, 0)
                    var waited = 0
                    while (waited < 4_000 && handler.player.mediaItemCount < 3) {
                        delay(100L)
                        waited += 100
                    }
                    require(handler.player.mediaItemCount == 3) {
                        "Expected 3 items in playlist queue, got ${handler.player.mediaItemCount}"
                    }
                    require(handler.controlState.value.isNextAvailable) {
                        "Next arrow (>>) must be enabled on multi-track playlist!"
                    }
                    require(handler.nowPlaying.value?.mediaId == tA.videoId) {
                        "Expected track A playing, got ${handler.nowPlaying.value?.mediaId}"
                    }

                    // A2. Verify iOS Lock Screen RemoteCommandCenter exposes Next/Prev (<< / >>) and NOT ±10s podcast skip!
                    withContext(Dispatchers.Main) {
                        val center = MPRemoteCommandCenter.sharedCommandCenter()
                        require(center.nextTrackCommand.isEnabled()) { "Lock Screen nextTrackCommand must be enabled" }
                        require(center.previousTrackCommand.isEnabled()) { "Lock Screen previousTrackCommand must be enabled" }
                        require(!center.skipForwardCommand.isEnabled()) { "Lock Screen skipForwardCommand (10s) must be disabled so Next (>>) shows" }
                        require(!center.skipBackwardCommand.isEnabled()) { "Lock Screen skipBackwardCommand (10s) must be disabled so Prev (<<) shows" }
                    }

                    // B. Tap Next -> advances to track B; Tap SkipToPrevious -> returns to track A
                    withContext(Dispatchers.Main) {
                        handler.onPlayerEvent(PlayerEvent.Next)
                    }
                    delay(300L)
                    require(handler.nowPlaying.value?.mediaId == tB.videoId) {
                        "Next (>>) failed to advance to Track B; current=${handler.nowPlaying.value?.mediaId}"
                    }
                    withContext(Dispatchers.Main) {
                        handler.onPlayerEvent(PlayerEvent.SkipToPrevious)
                    }
                    delay(300L)
                    require(handler.nowPlaying.value?.mediaId == tA.videoId) {
                        "Previous (<<) failed to return to Track A; current=${handler.nowPlaying.value?.mediaId}"
                    }

                    // C. Play Next + Swap
                    handler.playNext(tD)
                    require(handler.player.mediaItemCount == 4) {
                        "playNext failed: count=${handler.player.mediaItemCount}"
                    }
                    require(handler.queueData.value?.data?.listTracks?.getOrNull(1)?.videoId == tD.videoId) {
                        "playNext did not place track D at index 1"
                    }
                    handler.swap(1, 2)
                    require(handler.queueData.value?.data?.listTracks?.getOrNull(2)?.videoId == tD.videoId) {
                        "swap(1, 2) did not move track D to index 2"
                    }

                    // D. Shuffle toggle + Repeat cycle + Playback Speed + Audio Outputs + Sleep Timer
                    withContext(Dispatchers.Main) {
                        handler.onPlayerEvent(PlayerEvent.Shuffle)
                    }
                    require(handler.controlState.value.isShuffle && handler.player.shuffleModeEnabled) {
                        "Shuffle failed to enable"
                    }
                    require(handler.controlState.value.isNextAvailable) {
                        "Next arrow disabled under Shuffle"
                    }
                    withContext(Dispatchers.Main) {
                        handler.onPlayerEvent(PlayerEvent.Shuffle)
                    }
                    require(!handler.controlState.value.isShuffle) { "Shuffle failed to disable" }

                    withContext(Dispatchers.Main) {
                        handler.onPlayerEvent(PlayerEvent.Repeat) // None -> All
                        require(handler.controlState.value.repeatState == RepeatState.All) { "Repeat All failed" }
                        handler.onPlayerEvent(PlayerEvent.Repeat) // All -> One
                        require(handler.controlState.value.repeatState == RepeatState.One) { "Repeat One failed" }
                        handler.onPlayerEvent(PlayerEvent.Repeat) // One -> None
                        require(handler.controlState.value.repeatState == RepeatState.None) { "Repeat None failed" }

                        handler.player.playbackParameters = GenericPlaybackParameters(speed = 1.5f, pitch = 1.0f)
                        require(handler.player.playbackParameters.speed == 1.5f) { "Playback speed 1.5x not applied" }
                        handler.player.playbackParameters = GenericPlaybackParameters.DEFAULT

                        handler.player.refreshAudioOutputs()
                        require(handler.player.audioOutputs.value.isNotEmpty()) { "Audio outputs list is empty on iOS" }

                        handler.sleepStart(Int.MAX_VALUE)
                        require(
                            handler.sleepTimerState.value.timeRemaining == -1 &&
                                handler.sleepTimerState.value.songsRemaining == 1,
                        ) {
                            "Sleep timer end-of-song sentinel broken: ${handler.sleepTimerState.value}"
                        }
                        handler.sleepStop()
                        require(!handler.sleepTimerState.value.isActive) { "sleepStop failed" }
                    }

                    // E. Single song click -> getRelated expands queue & enables Next arrow!
                    val realSong = syntheticTrack("dQw4w9WgXcQ", "Never Gonna Give You Up", "Rick Astley", 213)
                    handler.reset()
                    handler.loadMediaItem(realSong, Config.SONG_CLICK, 0)
                    var relWait = 0
                    while (relWait < 12_000 && handler.player.mediaItemCount <= 1) {
                        delay(250L)
                        relWait += 250
                    }
                    val relatedCount = handler.player.mediaItemCount
                    val relatedNext = handler.controlState.value.isNextAvailable

                    // Clean up after queue tests
                    withContext(Dispatchers.Main) {
                        handler.resetSongAndQueue()
                    }
                    require(relatedCount > 1 && relatedNext) {
                        "Single-song getRelated failed to expand queue (count=$relatedCount next=$relatedNext)"
                    }
                    "playlist=3->next->prev->playNext->swap->shuffle->repeat->speed1.5x->outputs=${handler.player.audioOutputs.value.size}->sleepEndOfSong->related=$relatedCount"
                }
            if (queueAudit.isSuccess) {
                println("SIM_AUDIT: [PASS] Full Playback & Queue Parity: ${queueAudit.getOrNull()} in ${queueMark.elapsedNow().inWholeMilliseconds}ms")
            } else {
                val err = queueAudit.exceptionOrNull()?.message ?: queueAudit.exceptionOrNull().toString()
                println("SIM_AUDIT: [FAIL] Full Playback & Queue Parity: $err in ${queueMark.elapsedNow().inWholeMilliseconds}ms")
                failures.add("QueueParity:$err")
            }
        }

        // 8. Coil3 Darwin image load check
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

        // 9. Stream resolution + AVPlayer ReadyToPlay check
        val streamMark = clock.markNow()
        val testVideoId = "dQw4w9WgXcQ"
        val songRepo = koin.get<SongRepository>()
        val streamRepo = koin.get<StreamRepository>()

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
