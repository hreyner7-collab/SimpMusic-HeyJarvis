package com.maxrave.simpmusic.di

import com.maxrave.simpmusic.viewModel.AlbumViewModel
import com.maxrave.simpmusic.alarm.WakeUpAlarmManager
import com.maxrave.simpmusic.backup.CloudBackupManager
import com.maxrave.simpmusic.bookmarks.TrackBookmarkManager
import com.maxrave.simpmusic.collab.CollaborativeRoomManager
import com.maxrave.simpmusic.handoff.PlaybackHandoffManager
import com.maxrave.simpmusic.hotkeys.GlobalHotkeyManager
import com.maxrave.simpmusic.localaudio.LocalAudioLibraryManager
import com.maxrave.simpmusic.portability.PlaylistPortabilityManager
import com.maxrave.simpmusic.smartplaylist.SmartPlaylistManager
import com.maxrave.simpmusic.smarthome.SmartSpeakerManager
import com.maxrave.simpmusic.smarthome.WholeHomeAudioManager
import com.maxrave.simpmusic.webremote.LanWebRemoteManager
import com.maxrave.simpmusic.utils.DeviceAudioProfileController
import com.maxrave.simpmusic.utils.StreamPrewarmer
import com.maxrave.simpmusic.utils.VersionManager
import com.maxrave.simpmusic.utils.WifiPlaylistAutoSyncManager
import com.maxrave.simpmusic.viewModel.AnalyticsViewModel
import com.maxrave.simpmusic.viewModel.ListenTogetherSettingsViewModel
import com.maxrave.simpmusic.viewModel.ListenTogetherViewModel
import com.maxrave.simpmusic.viewModel.ArtistViewModel
import com.maxrave.simpmusic.viewModel.BrowseViewModel
import com.maxrave.simpmusic.viewModel.BrowserLoginViewModel
import com.maxrave.simpmusic.viewModel.CommentsViewModel
import com.maxrave.simpmusic.viewModel.SoundCloudPlayerViewModel
import com.maxrave.simpmusic.viewModel.HomeViewModel
import com.maxrave.simpmusic.viewModel.ImportViewModel
import com.maxrave.simpmusic.viewModel.LibraryDynamicPlaylistViewModel
import com.maxrave.simpmusic.viewModel.LibrarySidebarViewModel
import com.maxrave.simpmusic.viewModel.LibraryViewModel
import com.maxrave.simpmusic.viewModel.LocalPlaylistViewModel
import com.maxrave.simpmusic.viewModel.LibrarySyncHostViewModel
import com.maxrave.simpmusic.viewModel.LibrarySyncPhoneViewModel
import com.maxrave.simpmusic.viewModel.LogInViewModel
import com.maxrave.simpmusic.viewModel.LoginSyncHostViewModel
import com.maxrave.simpmusic.viewModel.LoginSyncSenderViewModel
import com.maxrave.simpmusic.viewModel.MoodViewModel
import com.maxrave.simpmusic.viewModel.MoreAlbumsViewModel
import com.maxrave.simpmusic.viewModel.NotificationViewModel
import com.maxrave.simpmusic.viewModel.NowPlayingBottomSheetViewModel
import com.maxrave.simpmusic.viewModel.PlaylistViewModel
import com.maxrave.simpmusic.viewModel.PodcastViewModel
import com.maxrave.simpmusic.viewModel.SearchViewModel
import com.maxrave.simpmusic.viewModel.AutoEqViewModel
import com.maxrave.simpmusic.viewModel.SettingsViewModel
import com.maxrave.simpmusic.viewModel.SharedViewModel
import com.maxrave.simpmusic.viewModel.SongSelectionViewModel
import com.maxrave.simpmusic.viewModel.TasteViewModel
import com.maxrave.simpmusic.viewModel.WrappedViewModel
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val viewModelModule =
    module {
        single {
            StreamPrewarmer(
                streamRepository = get(),
                dataStoreManager = get(),
                songRepository = get(),
            )
        }
        single {
            WifiPlaylistAutoSyncManager(
                dataStoreManager = get(),
                localPlaylistRepository = get(),
                playlistRepository = get(),
                songRepository = get(),
                downloadHandler = get(),
            )
        }
        single {
            DeviceAudioProfileController(
                dataStoreManager = get(),
                mediaPlayerHandler = get(),
            )
        }
        single {
            PlaybackHandoffManager(
                mediaPlayerHandler = get(),
                dataStoreManager = get(),
                accountRepository = get(),
            )
        }
        single {
            CollaborativeRoomManager(
                listenTogetherRepository = get(),
                handoffManager = get(),
                mediaPlayerHandler = get(),
            )
        }
        single {
            CloudBackupManager(
                dataStoreManager = get(),
                analyticsRepository = get(),
                songRepository = get(),
                localPlaylistRepository = get(),
            )
        }
        single {
            SmartSpeakerManager(
                mediaPlayerHandler = get(),
                streamRepository = get(),
                dataStoreManager = get(),
            )
        }
        single {
            WholeHomeAudioManager(
                mediaPlayerHandler = get(),
                handoffManager = get(),
            )
        }
        single {
            LocalAudioLibraryManager(
                dataStoreManager = get(),
                mediaPlayerHandler = get(),
            )
        }
        single {
            SmartPlaylistManager(
                dataStoreManager = get(),
                songRepository = get(),
                analyticsRepository = get(),
                mediaPlayerHandler = get(),
            )
        }
        single {
            PlaylistPortabilityManager(
                localPlaylistRepository = get(),
                searchRepository = get(),
            )
        }
        single {
            TrackBookmarkManager(
                dataStoreManager = get(),
                mediaPlayerHandler = get(),
            )
        }
        single {
            WakeUpAlarmManager(
                dataStoreManager = get(),
                mediaPlayerHandler = get(),
                songRepository = get(),
                localPlaylistRepository = get(),
            )
        }
        single {
            GlobalHotkeyManager(
                dataStoreManager = get(),
                mediaPlayerHandler = get(),
            )
        }
        single {
            LanWebRemoteManager(
                dataStoreManager = get(),
                mediaPlayerHandler = get(),
            )
        }
        single {
            com.maxrave.simpmusic.lighting.SmartLightingManager(
                dataStoreManager = get(),
                mediaPlayerHandler = get(),
            )
        }
        single {
            com.maxrave.simpmusic.autoflow.AutoFlowQueueManager(
                mediaPlayerHandler = get(),
                songRepository = get(),
            )
        }
        single {
            SharedViewModel(
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
            )
        }
        single {
            SearchViewModel(
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            SongSelectionViewModel(
                get(),
                get(),
            )
        }
        // Only one of these resolves on a given platform: Desktop binds the host repository, Android the
        // sender. Koin resolves dependencies when a ViewModel is created, not when it is declared.
        viewModel { LoginSyncHostViewModel(get()) }
        viewModel { LoginSyncSenderViewModel(get(), get()) }
        viewModel { LibrarySyncHostViewModel(get()) }
        viewModel { LibrarySyncPhoneViewModel(get()) }
        viewModel { BrowserLoginViewModel(get()) }
        viewModel { com.maxrave.simpmusic.viewModel.SpotifyOwnAppViewModel(get(), get()) }
        viewModel { CommentsViewModel(get(), get()) }
        viewModel { SoundCloudPlayerViewModel(get()) }
        viewModel {
            NowPlayingBottomSheetViewModel(
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            LibraryViewModel(
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            LibraryDynamicPlaylistViewModel(
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            ImportViewModel(
                get(),
            )
        }
        viewModel {
            AlbumViewModel(
                get(),
                get(),
            )
        }
        viewModel {
            HomeViewModel(
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            AutoEqViewModel(
                get(),
                get(),
            )
        }
        viewModel {
            SettingsViewModel(
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            ArtistViewModel(
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            PlaylistViewModel(
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            LogInViewModel(
                get(),
                get(),
            )
        }
        viewModel {
            PodcastViewModel(
                get(),
            )
        }
        viewModel {
            MoreAlbumsViewModel(
                get(),
            )
        }
        viewModel {
            BrowseViewModel(
                get(),
            )
        }
        viewModel {
            LibrarySidebarViewModel(
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            LocalPlaylistViewModel(
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            NotificationViewModel(
                get(),
            )
        }
        viewModel {
            MoodViewModel(
                get(),
                get(),
            )
        }
        viewModel {
            AnalyticsViewModel(
                get(),
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            WrappedViewModel(
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            TasteViewModel(
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
            )
        }
        viewModel {
            ListenTogetherSettingsViewModel(get())
        }
        viewModel {
            ListenTogetherViewModel(
                repository = get(),
                dataStore = get(),
                bridge = get(),
                collaborativeRoomManager = get(),
                mediaPlayerHandler = get(),
                searchRepository = get(),
            )
        }

    }
