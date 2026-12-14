package com.maxrave.simpmusic.expect

import com.maxrave.domain.data.model.update.UpdateData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

actual object AppUpdater {
    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    actual val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    actual fun startUpdate(tagName: String?) {
        val url =
            if (!tagName.isNullOrBlank()) {
                "https://github.com/hreyner7-collab/SimpMusic-HeyJarvis/releases/tag/$tagName"
            } else {
                "https://github.com/hreyner7-collab/SimpMusic-HeyJarvis/releases"
            }
        openUrl(url)
        _state.value = AppUpdateState.Idle
    }

    actual fun resetState() {
        _state.value = AppUpdateState.Idle
    }

    actual suspend fun latestRelease(): UpdateData? = null
}
