package com.example.player

import androidx.media3.common.TrackGroup
import com.example.stream.Channel

enum class AspectMode(val label: String) {
    FIT("Fit"),
    FILL("Fill"),
    ZOOM("Zoom"),
}

enum class SurfaceMode(val shortLabel: String, val displayLabel: String) {
    SURFACE("HW", "SurfaceView"),
    TEXTURE("TX", "TextureView"),
}

data class VideoQualityOption(
    val id: String,
    val label: String,
    val bitrateKbps: Int,
    val trackGroup: TrackGroup?,
    val trackIndex: Int,
    val isSelected: Boolean,
)

data class AudioTrackOption(
    val id: String,
    val label: String,
    val trackGroup: TrackGroup,
    val trackIndex: Int,
    val isSelected: Boolean,
)

data class PlayerUiState(
    val currentChannel: Channel = Channel(),
    val channelList: List<Channel> = emptyList(),
    val currentIndex: Int = -1,
    val isResolving: Boolean = true,
    val statusText: String = "Resolving stream…",
    val isBuffering: Boolean = false,
    val isPlaying: Boolean = false,
    val firstFrameRendered: Boolean = false,
    val videoResolution: String = "",
    val surfaceMode: SurfaceMode = SurfaceMode.SURFACE,
    val isMuted: Boolean = false,
    val isLocked: Boolean = false,
    val showControls: Boolean = true,
    val showChannelDrawer: Boolean = false,
    val showTrackSheet: Boolean = false,
    val aspectMode: AspectMode = AspectMode.FIT,
    val formatBadge: String = "",
    val drmBadge: String = "",
    val sourceLabel: String = "",
    val autoRefreshActive: Boolean = false,
    val nextRefreshSeconds: Int = 360,
    val errorMessage: String? = null,
    val videoQualities: List<VideoQualityOption> = emptyList(),
    val audioTracks: List<AudioTrackOption> = emptyList(),
)
