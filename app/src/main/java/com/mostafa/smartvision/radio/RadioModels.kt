package com.mostafa.smartvision.radio

import androidx.annotation.Keep

@Keep
data class RadioStation(
    val id: String,
    val name: String,
    val streamUrl: String,
    val fallbackUrl: String? = null,
    val isMaspero: Boolean = false,
    val bitrateKbps: Int = 0,
    val countryCode: String = "",
    val category: String = "",
    val tags: String = "",
    val homepage: String = "",
    val isUserAdded: Boolean = false,
    val customName: String? = null
) {
    fun displayName(): String = customName?.takeIf { it.isNotBlank() } ?: name
}

@Keep
data class TvChannel(
    val id: String,
    val name: String,
    val streamUrl: String,
    val fallbackUrl: String? = null,
    val categories: List<String> = emptyList(),
    val countryCode: String = "",
    val isAudioOnly: Boolean = true,
    val isExperimentalYoutube: Boolean = false,
    val customName: String? = null
) {
    fun displayName(): String = customName?.takeIf { it.isNotBlank() } ?: name
}

@Keep
data class M3uSource(
    val id: String,
    val title: String,
    val url: String,
    val scope: String
)

@Keep
data class RadioSectionConfig(
    val id: String,
    val title: String,
    val isCustom: Boolean = false
)

enum class PlaybackMode {
    DIRECT,
    HLS_ADAPTIVE,
    MASPERO_RESOLVER,
    UNSUPPORTED_YOUTUBE
}

data class PlaybackState(
    val isPlaying: Boolean = false,
    val isPaused: Boolean = false,
    val isBuffering: Boolean = false,
    val isRecording: Boolean = false,
    val nowPlaying: String = "",
    val recSeconds: Long = 0L,
    val recMb: Double = 0.0,
    val sleepRemainingMin: Int = 0,
    val playerType: String = "",
    val streamType: String = "",
    val currentTitle: String = "",
    val currentUrl: String = "",
    val statusMessage: String = "جاهز"
)
