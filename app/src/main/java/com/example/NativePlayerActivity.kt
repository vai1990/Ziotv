package com.example

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.player.AspectMode
import com.example.player.AudioTrackOption
import com.example.player.FireTvCompatDrm
import com.example.player.PlayerOverlayScreen
import com.example.player.PlayerUiState
import com.example.player.SurfaceMode
import com.example.player.VideoQualityOption
import com.example.stream.Channel
import com.example.stream.ChannelRepository
import com.example.stream.HybridStreamResolver
import com.example.stream.LegacyTlsHelper
import com.example.stream.ResolvedStreamConfig
import com.example.stream.SessionCookieJar
import com.example.stream.StreamOkHttpFactory
import com.example.stream.StreamRequestContext
import com.example.stream.StreamResolutionOutcome
import com.example.ui.theme.PlusTvTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.IOException
import java.nio.charset.StandardCharsets

@OptIn(UnstableApi::class)
class NativePlayerActivity : ComponentActivity() {

    private var exoPlayer: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var videoHostContainer: FrameLayout? = null

    @Volatile
    private var requestContext: StreamRequestContext = StreamRequestContext()

    private val sessionCookieJar = SessionCookieJar()
    private lateinit var playbackOkHttpClient: OkHttpClient
    private lateinit var hybridResolver: HybridStreamResolver
    private lateinit var channelRepository: ChannelRepository

    private var automationJob: Job? = null
    private var autoRefreshJob: Job? = null
    private var frameWatchdogJob: Job? = null
    private var currentResolvedConfig: ResolvedStreamConfig? = null
    private var midStreamRetryAttempted: Boolean = false
    private var surfaceFallbackAttempted: Boolean = false
    private var forceNonSecureL3Mode: Boolean = FireTvCompatDrm.shouldForceNonSecureL3ByDefault()
    private var l3FallbackRetryAttempted: Boolean = false
    private var lastLoadErrorDetail: String? = null

    private val uiState = MutableStateFlow(PlayerUiState())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        LegacyTlsHelper.init(this)
        window.setBackgroundDrawable(ColorDrawable(AndroidColor.BLACK))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
                    navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
                )
            }
        }
        applyImmersiveSystemBars()

        playbackOkHttpClient = StreamOkHttpFactory.createPlaybackClient(
            cookieJar = sessionCookieJar,
            contextProvider = { requestContext },
        )
        hybridResolver = HybridStreamResolver(
            onContextUpdated = { updatedContext -> requestContext = updatedContext },
        )
        channelRepository = ChannelRepository(this)

        createPlayer()

        val initialChannel = Channel.fromIntent(intent)
        if (initialChannel != null) {
            uiState.update { it.copy(currentChannel = initialChannel) }
            runHybridAutomation(initialChannel, isSilentRefresh = false)
        } else {
            uiState.update {
                it.copy(
                    isResolving = false,
                    errorMessage = getString(R.string.error_playback_failed),
                )
            }
        }

        loadChannelListFromApi()

        // Host PlayerView natively in a FrameLayout OUTSIDE Jetpack Compose so SurfaceView
        // renders directly on the Fire TV Stick 2nd Gen (MT8127 / API 22) Hardware Composer plane
        // (required for ClearKey MediaCrypto DRM video) beneath a transparent ComposeView HUD.
        val rootContainer = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(AndroidColor.TRANSPARENT)
        }
        val videoContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(AndroidColor.TRANSPARENT)
        }
        videoHostContainer = videoContainer

        val overlayComposeView = ComposeView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(AndroidColor.TRANSPARENT)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }

        rootContainer.addView(videoContainer)
        rootContainer.addView(overlayComposeView)
        setContentView(rootContainer)

        mountPlayerView(SurfaceMode.SURFACE)

        overlayComposeView.setContent {
            val state by uiState.collectAsStateWithLifecycle()

            LaunchedEffect(
                state.showControls,
                state.isPlaying,
                state.firstFrameRendered,
                state.showChannelDrawer,
                state.showTrackSheet,
            ) {
                if (state.showControls &&
                    state.isPlaying &&
                    state.firstFrameRendered &&
                    !state.showChannelDrawer &&
                    !state.showTrackSheet
                ) {
                    delay(4500L)
                    uiState.update { it.copy(showControls = false) }
                }
            }

            BackHandler(enabled = state.showChannelDrawer || state.showTrackSheet) {
                uiState.update { it.copy(showChannelDrawer = false, showTrackSheet = false) }
            }

            PlusTvTheme {
                PlayerOverlayScreen(
                    state = state,
                    onToggleControls = {
                        uiState.update { it.copy(showControls = !it.showControls) }
                    },
                    onBack = { finish() },
                    onPlayPause = { togglePlayPause() },
                    onPrevChannel = { switchByOffset(-1) },
                    onNextChannel = { switchByOffset(+1) },
                    onRetry = {
                        midStreamRetryAttempted = false
                        surfaceFallbackAttempted = false
                        runHybridAutomation(uiState.value.currentChannel, isSilentRefresh = false)
                    },
                    onRefreshStream = {
                        midStreamRetryAttempted = false
                        surfaceFallbackAttempted = false
                        runHybridAutomation(uiState.value.currentChannel, isSilentRefresh = false)
                    },
                    onToggleMute = { toggleMute() },
                    onCycleAspectRatio = { cycleAspectRatio() },
                    onToggleSurfaceMode = { toggleSurfaceMode() },
                    onToggleLock = {
                        uiState.update { it.copy(isLocked = !it.isLocked, showControls = true) }
                    },
                    onToggleOrientation = { toggleScreenOrientation() },
                    onOpenChannelDrawer = {
                        uiState.update { it.copy(showChannelDrawer = true, showControls = false) }
                    },
                    onCloseChannelDrawer = {
                        uiState.update { it.copy(showChannelDrawer = false) }
                    },
                    onSelectChannel = { channel ->
                        uiState.update { it.copy(showChannelDrawer = false, showControls = true) }
                        switchToChannel(channel)
                    },
                    onOpenTrackSheet = {
                        refreshTrackOptions()
                        uiState.update { it.copy(showTrackSheet = true, showControls = false) }
                    },
                    onCloseTrackSheet = {
                        uiState.update { it.copy(showTrackSheet = false) }
                    },
                    onSelectVideoQuality = { option ->
                        applyVideoQuality(option)
                        uiState.update { it.copy(showTrackSheet = false) }
                    },
                    onSelectAudioTrack = { option ->
                        applyAudioTrack(option)
                        uiState.update { it.copy(showTrackSheet = false) }
                    },
                )
            }
        }
    }

    private fun mountPlayerView(mode: SurfaceMode) {
        val host = videoHostContainer ?: return
        playerView?.player = null
        host.removeAllViews()
        val layoutRes = when (mode) {
            SurfaceMode.SURFACE -> R.layout.player_view_surface
            SurfaceMode.TEXTURE -> R.layout.player_view_texture
        }
        val inflated = LayoutInflater.from(this).inflate(layoutRes, host, false) as PlayerView
        inflated.apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
            useController = false
            keepScreenOn = true
            setShutterBackgroundColor(AndroidColor.BLACK)
            resizeMode = aspectModeToResizeMode(uiState.value.aspectMode)
            player = exoPlayer
        }
        host.addView(inflated)
        playerView = inflated
        uiState.update { it.copy(surfaceMode = mode) }
    }

    private fun toggleSurfaceMode() {
        val next = if (uiState.value.surfaceMode == SurfaceMode.SURFACE) {
            SurfaceMode.TEXTURE
        } else {
            SurfaceMode.SURFACE
        }
        uiState.update {
            it.copy(
                firstFrameRendered = false,
                statusText = "Switched video surface to ${next.displayLabel}…",
            )
        }
        mountPlayerView(next)
        if (exoPlayer?.playbackState == Player.STATE_READY) {
            startFirstFrameWatchdog()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val newChannel = Channel.fromIntent(intent) ?: return
        switchToChannel(newChannel)
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveSystemBars()
        exoPlayer?.playWhenReady = true
    }

    override fun onPause() {
        super.onPause()
        exoPlayer?.playWhenReady = false
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val state = uiState.value
        if (!state.showChannelDrawer && !state.showTrackSheet) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                    switchByOffset(+1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    switchByOffset(-1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MENU -> {
                    uiState.update { it.copy(showChannelDrawer = true, showControls = false) }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    refreshTrackOptions()
                    uiState.update { it.copy(showTrackSheet = true, showControls = false) }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (state.errorMessage != null) {
                        midStreamRetryAttempted = false
                        runHybridAutomation(state.currentChannel, isSilentRefresh = false)
                    } else {
                        uiState.update { it.copy(showControls = !it.showControls) }
                    }
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    togglePlayPause()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    cycleAspectRatio()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    midStreamRetryAttempted = false
                    runHybridAutomation(state.currentChannel, isSilentRefresh = false)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        super.onDestroy()
        automationJob?.cancel()
        autoRefreshJob?.cancel()
        frameWatchdogJob?.cancel()
        sessionCookieJar.clear()
        playerView?.player = null
        playerView = null
        videoHostContainer = null
        exoPlayer?.removeAnalyticsListener(analyticsListener)
        exoPlayer?.release()
        exoPlayer = null
    }

    private fun createPlayer() {
        if (exoPlayer != null) return
        val dataSourceFactory = OkHttpDataSource.Factory(playbackOkHttpClient)
            .setUserAgent(null)
        val defaultMediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)

        // Enable decoder fallback and, on Fire OS 5 / L3 mode, block `.secure` video decoders
        // (`OMX.MTK.VIDEO.DECODER.AVC.secure`) that fail with UREE_OpenFd Permission denied.
        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .apply {
                if (forceNonSecureL3Mode) {
                    setMediaCodecSelector(FireTvCompatDrm.createNonSecureMediaCodecSelector())
                }
            }

        val trackSelector = DefaultTrackSelector(this).apply {
            val paramsBuilder = buildUponParameters()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                // Fire TV Stick 2nd Gen (MT8127 / API 22): prefer H.264 first, then HEVC,
                // keep default auto-selection within 720p @ 30fps, and ALLOW tracks that report
                // FORMAT_EXCEEDS_CAPABILITIES so HEVC-only JioTV HD channels (e.g. Star Plus HD
                // video/hevc 1280x720) still play via OMX.MTK.VIDEO.DECODER.HEVC / OMX.google.hevc.decoder!
                paramsBuilder
                    .setPreferredVideoMimeTypes(MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265)
                    .setMaxVideoSize(1280, 720)
                    .setMaxVideoFrameRate(30)
                    .setExceedRendererCapabilitiesIfNecessary(true)
                    .setExceedVideoConstraintsIfNecessary(true)
            } else {
                paramsBuilder
                    .setExceedRendererCapabilitiesIfNecessary(true)
                    .setExceedVideoConstraintsIfNecessary(true)
            }
            setParameters(paramsBuilder)
        }

        // Memory-friendly live TV buffers for 1 GB RAM Fire TV Stick 2nd Gen
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 6_000,
                /* maxBufferMs = */ 20_000,
                /* bufferForPlaybackMs = */ 1_500,
                /* bufferForPlaybackAfterRebufferMs = */ 3_000,
            )
            .build()

        exoPlayer = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(defaultMediaSourceFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .build()
            .apply {
                playWhenReady = true
                addListener(playerListener)
                addAnalyticsListener(analyticsListener)
            }
    }

    private fun recreatePlayerForNonSecureL3Fallback() {
        forceNonSecureL3Mode = true
        l3FallbackRetryAttempted = true
        playerView?.player = null
        exoPlayer?.removeAnalyticsListener(analyticsListener)
        exoPlayer?.removeListener(playerListener)
        exoPlayer?.release()
        exoPlayer = null
        createPlayer()
        mountPlayerView(SurfaceMode.SURFACE)
        val config = currentResolvedConfig
        if (config != null) {
            uiState.update {
                it.copy(
                    isBuffering = true,
                    firstFrameRendered = false,
                    errorMessage = null,
                    statusText = "Switching to L3 non-secure decoder…",
                )
            }
            initOrRefreshPlayback(config)
        }
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onDrmSessionManagerError(
            eventTime: AnalyticsListener.EventTime,
            error: Exception,
        ) {
            val detail = error.localizedMessage ?: error.javaClass.simpleName
            uiState.update {
                it.copy(
                    isResolving = false,
                    isBuffering = false,
                    showControls = true,
                    errorMessage = "ClearKey DRM error: $detail",
                )
            }
        }

        override fun onVideoCodecError(
            eventTime: AnalyticsListener.EventTime,
            videoCodecError: Exception,
        ) {
            if (!l3FallbackRetryAttempted && FireTvCompatDrm.isSecureDecoderCryptoError(videoCodecError)) {
                recreatePlayerForNonSecureL3Fallback()
                return
            }
            val detail = videoCodecError.localizedMessage ?: videoCodecError.javaClass.simpleName
            uiState.update {
                it.copy(
                    isResolving = false,
                    isBuffering = false,
                    showControls = true,
                    errorMessage = "Video decoder error: $detail",
                )
            }
        }

        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            error: IOException,
            wasCanceled: Boolean,
        ) {
            if (!wasCanceled) {
                lastLoadErrorDetail = error.localizedMessage ?: error.javaClass.simpleName
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            frameWatchdogJob?.cancel()
            uiState.update {
                it.copy(
                    firstFrameRendered = true,
                    isBuffering = false,
                    isResolving = false,
                    errorMessage = null,
                )
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                val resLabel = when {
                    videoSize.height >= 1080 -> "1080p"
                    videoSize.height >= 720 -> "720p"
                    videoSize.height >= 540 -> "540p"
                    else -> "${videoSize.width}x${videoSize.height}"
                }
                uiState.update { it.copy(videoResolution = resLabel) }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    uiState.update {
                        it.copy(
                            isBuffering = true,
                            statusText = if (it.firstFrameRendered) it.statusText else getString(R.string.status_buffering),
                            errorMessage = null,
                        )
                    }
                }
                Player.STATE_READY -> {
                    midStreamRetryAttempted = false
                    val alreadyRendered = uiState.value.firstFrameRendered
                    uiState.update {
                        it.copy(
                            isBuffering = false,
                            isResolving = false,
                            isPlaying = exoPlayer?.isPlaying == true,
                            statusText = if (alreadyRendered) it.statusText else getString(R.string.status_waiting_video),
                            errorMessage = null,
                        )
                    }
                    refreshTrackOptions()
                    if (!alreadyRendered) {
                        startFirstFrameWatchdog()
                    }
                }
                Player.STATE_ENDED -> {
                    val current = uiState.value.currentChannel
                    if (current.url.isNotBlank() || current.id.isNotBlank()) {
                        runHybridAutomation(current, isSilentRefresh = true)
                    }
                }
                Player.STATE_IDLE -> {
                    uiState.update { it.copy(isBuffering = false) }
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            uiState.update { it.copy(isPlaying = isPlaying) }
        }

        override fun onTracksChanged(tracks: Tracks) {
            refreshTrackOptions()
        }

        override fun onPlayerError(error: PlaybackException) {
            frameWatchdogJob?.cancel()
            val httpError = findHttpResponseCodeException(error)
            val responseCode = httpError?.responseCode

            // If a secure hardware decoder fails with MediaCodec$CryptoException / UREE_OpenFd,
            // rebuild ExoPlayer in L3 non-secure SurfaceView mode and retry once automatically.
            if (!l3FallbackRetryAttempted && FireTvCompatDrm.isSecureDecoderCryptoError(error)) {
                recreatePlayerForNonSecureL3Fallback()
                return
            }

            // If a previously working live stream expired mid-playback with 403/401, refresh token once
            if ((responseCode == 403 || responseCode == 401) && !midStreamRetryAttempted) {
                midStreamRetryAttempted = true
                exoPlayer?.stop()
                runHybridAutomation(uiState.value.currentChannel, isSilentRefresh = false)
                return
            }

            val detail = when (responseCode) {
                403 -> "Stream rejected by server (HTTP 403). This channel may be geo-restricted or require a refreshed token."
                401 -> "Stream session expired (HTTP 401). Tap Retry to refresh."
                404 -> "Stream link is currently offline (HTTP 404)."
                451 -> "Stream geo-restricted (HTTP 451)."
                else -> buildString {
                    append(error.errorCodeName)
                    val causeMsg = error.cause?.localizedMessage ?: lastLoadErrorDetail
                    if (!causeMsg.isNullOrBlank()) {
                        append(": ")
                        append(causeMsg)
                    }
                }
            }
            uiState.update {
                it.copy(
                    isResolving = false,
                    isBuffering = false,
                    isPlaying = false,
                    showControls = true,
                    errorMessage = detail,
                )
            }
        }
    }

    private fun startFirstFrameWatchdog() {
        frameWatchdogJob?.cancel()
        frameWatchdogJob = lifecycleScope.launch {
            delay(6500L)
            val state = uiState.value
            if (state.firstFrameRendered || state.errorMessage != null) return@launch

            val player = exoPlayer ?: return@launch
            val tracks = player.currentTracks
            val videoGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
            val hasSelectedVideo = videoGroups.any { g ->
                (0 until g.length).any { g.isTrackSelected(it) }
            }
            val hasPlayableVideo = videoGroups.any { g ->
                (0 until g.length).any { g.isTrackSupported(it, /* allowExceedsCapabilities = */ true) }
            }

            // Only try TextureView fallback for non-DRM streams; DRM video requires SurfaceView.
            val isDrmActive = state.drmBadge.isNotBlank()
            if (hasSelectedVideo && !isDrmActive && !surfaceFallbackAttempted) {
                surfaceFallbackAttempted = true
                val fallbackMode = if (state.surfaceMode == SurfaceMode.SURFACE) {
                    SurfaceMode.TEXTURE
                } else {
                    SurfaceMode.SURFACE
                }
                uiState.update {
                    it.copy(statusText = "No frame on ${state.surfaceMode.displayLabel} — trying ${fallbackMode.displayLabel}…")
                }
                mountPlayerView(fallbackMode)
                delay(6500L)
                if (uiState.value.firstFrameRendered || uiState.value.errorMessage != null) return@launch
            }

            val reason = when {
                videoGroups.isEmpty() ->
                    "No video track found in stream." + (lastLoadErrorDetail?.let { " ($it)" } ?: "")
                !hasPlayableVideo -> {
                    val sampleGroup = videoGroups.firstOrNull()
                    val sampleFmt = sampleGroup?.getTrackFormat(0)
                    val mime = sampleFmt?.sampleMimeType ?: "unknown"
                    val res = if (sampleFmt != null && sampleFmt.width > 0) "${sampleFmt.width}x${sampleFmt.height}" else ""
                    val supportLabel = when (sampleGroup?.getTrackSupport(0)) {
                        C.FORMAT_HANDLED -> "HANDLED"
                        C.FORMAT_EXCEEDS_CAPABILITIES -> "EXCEEDS_CAP"
                        C.FORMAT_UNSUPPORTED_DRM -> "NO_DRM"
                        C.FORMAT_UNSUPPORTED_SUBTYPE -> "NO_CODEC"
                        else -> "UNSUPPORTED"
                    }
                    val decoders = runCatching {
                        FireTvCompatDrm.createNonSecureMediaCodecSelector()
                            .getDecoderInfos(mime, false, false)
                            .joinToString(",") { it.name }
                    }.getOrDefault("")
                    "Video codec/DRM not supported ($mime $res, $supportLabel). Decoders=[$decoders]."
                }
                else ->
                    "Audio/stream connected but video frame failed to render on SurfaceView." +
                        (lastLoadErrorDetail?.let { " ($it)" } ?: "")
            }

            uiState.update {
                it.copy(
                    isResolving = false,
                    isBuffering = false,
                    showControls = true,
                    errorMessage = reason,
                )
            }
        }
    }

    private fun findHttpResponseCodeException(error: Throwable?): HttpDataSource.InvalidResponseCodeException? {
        var current = error
        var depth = 0
        while (current != null && depth < 10) {
            if (current is HttpDataSource.InvalidResponseCodeException) return current
            current = current.cause
            depth++
        }
        return null
    }

    private fun runHybridAutomation(
        channel: Channel,
        isSilentRefresh: Boolean,
    ) {
        automationJob?.cancel()
        if (!isSilentRefresh) {
            autoRefreshJob?.cancel()
            frameWatchdogJob?.cancel()
            surfaceFallbackAttempted = false
            lastLoadErrorDetail = null
            exoPlayer?.stop()
            sessionCookieJar.clear()
            requestContext = StreamRequestContext(
                activeCookie = channel.cookie,
                customUserAgent = channel.userAgent,
                customReferer = channel.referer,
                customOrigin = channel.origin,
            )
            uiState.update {
                it.copy(
                    currentChannel = channel,
                    isResolving = true,
                    isBuffering = false,
                    firstFrameRendered = false,
                    videoResolution = "",
                    errorMessage = null,
                    statusText = getString(R.string.status_resolving_stream),
                    formatBadge = "",
                    drmBadge = "",
                    sourceLabel = "",
                    autoRefreshActive = false,
                )
            }
        }

        automationJob = lifecycleScope.launch {
            try {
                when (
                    val outcome = hybridResolver.runHybridAutomation(
                        channel = channel,
                        onStatus = { status ->
                            if (!isSilentRefresh) {
                                uiState.update { it.copy(statusText = status) }
                            }
                        },
                    )
                ) {
                    is StreamResolutionOutcome.AccessBlocked -> {
                        if (!isSilentRefresh) {
                            uiState.update {
                                it.copy(
                                    isResolving = false,
                                    isBuffering = false,
                                    isPlaying = false,
                                    showControls = true,
                                    errorMessage = outcome.message,
                                )
                            }
                        }
                    }

                    is StreamResolutionOutcome.Success -> {
                        val resolved = outcome.config
                        requestContext = StreamRequestContext(
                            activeCookie = resolved.activeCookie,
                            provider = resolved.provider,
                            customUserAgent = resolved.customUserAgent,
                            customReferer = resolved.customReferer,
                            customOrigin = resolved.customOrigin,
                        )
                        currentResolvedConfig = resolved

                        val formatLabel = when (resolved.mimeType) {
                            MimeTypes.APPLICATION_MPD -> "DASH"
                            MimeTypes.APPLICATION_M3U8 -> "HLS"
                            else -> "LIVE"
                        }
                        val drmLabel = when {
                            resolved.licenseUrl.isNotBlank() -> "CLEARKEY URL"
                            !resolved.clearKeyPayloadJson.isNullOrBlank() -> "CLEARKEY"
                            else -> ""
                        }

                        uiState.update {
                            it.copy(
                                isResolving = false,
                                formatBadge = formatLabel,
                                drmBadge = drmLabel,
                                sourceLabel = resolved.sourceLabel,
                                autoRefreshActive = resolved.requiresAutoRefresh,
                                nextRefreshSeconds = (HybridStreamResolver.JIO_AUTO_REFRESH_INTERVAL_MS / 1000L).toInt(),
                            )
                        }

                        initOrRefreshPlayback(resolved)

                        if (resolved.requiresAutoRefresh) {
                            scheduleAutoRefresh(channel)
                        }
                    }
                }
            } catch (e: Exception) {
                if (!isSilentRefresh) {
                    uiState.update {
                        it.copy(
                            isResolving = false,
                            errorMessage = e.localizedMessage ?: getString(R.string.error_playback_failed),
                        )
                    }
                }
            }
        }
    }

    private fun initOrRefreshPlayback(config: ResolvedStreamConfig) {
        val player = exoPlayer ?: run {
            createPlayer()
            exoPlayer
        } ?: return

        frameWatchdogJob?.cancel()
        lastLoadErrorDetail = null
        if (playerView?.player !== player) {
            playerView?.player = player
        }

        val okHttpDataSourceFactory = OkHttpDataSource.Factory(playbackOkHttpClient)
            .setUserAgent(null)
        val mediaSourceFactory = DefaultMediaSourceFactory(okHttpDataSourceFactory)

        val isDash = config.mimeType == MimeTypes.APPLICATION_MPD
        val needsClearKey = isDash && (config.licenseUrl.isNotBlank() || !config.clearKeyPayloadJson.isNullOrBlank())

        // Always enforce SurfaceView for DRM streams (TextureView cannot render DRM surfaces).
        if (needsClearKey && uiState.value.surfaceMode != SurfaceMode.SURFACE) {
            mountPlayerView(SurfaceMode.SURFACE)
        }

        val drmSessionManager: DefaultDrmSessionManager? = if (needsClearKey) {
            // Use FrameworkMediaDrm.isCryptoSchemeSupported(C.CLEARKEY_UUID), which automatically
            // maps C.CLEARKEY_UUID -> C.COMMON_PSSH_UUID on API < 27 (Android 5.1.1 / Fire OS 5).
            val clearKeySupported = runCatching {
                FrameworkMediaDrm.isCryptoSchemeSupported(C.CLEARKEY_UUID)
            }.getOrDefault(false)
            if (!clearKeySupported) {
                uiState.update {
                    it.copy(
                        isResolving = false,
                        isBuffering = false,
                        showControls = true,
                        errorMessage = "ClearKey DRM is not supported by this device (Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}). Try a non-DRM HLS channel.",
                    )
                }
                return
            }
            try {
                // CRITICAL FOR ANDROID 5.1.1 / FIRE OS 5 (MT8127 / API 22):
                // 1. ALWAYS pass C.CLEARKEY_UUID so Media3 runs adjustUuid() & ClearKeyUtil base64 fix.
                // 2. Use FireTvCompatDrm.createCompatExoMediaDrmProvider(forceNonSecureL3Mode) so:
                //    - Widevine sets securityLevel = "L3"
                //    - ClearKey & L3 report requiresSecureDecoder = false + forceAllowInsecureDecoderComponents = true
                //    preventing OMX.MTK.VIDEO.DECODER.AVC.secure UREE_OpenFd Permission denied crashes!
                // 3. ALWAYS enable multiSession=true because JioTV DASH manifests use separate KIDs
                //    for video and audio tracks.
                val callback = if (config.licenseUrl.isNotBlank()) {
                    HttpMediaDrmCallback(config.licenseUrl, okHttpDataSourceFactory)
                } else {
                    LocalMediaDrmCallback(config.clearKeyPayloadJson!!.toByteArray(StandardCharsets.UTF_8))
                }
                DefaultDrmSessionManager.Builder()
                    .setUuidAndExoMediaDrmProvider(
                        C.CLEARKEY_UUID,
                        FireTvCompatDrm.createCompatExoMediaDrmProvider(forceNonSecureL3 = forceNonSecureL3Mode),
                    )
                    .setMultiSession(true)
                    .setPlayClearSamplesWithoutKeys(true)
                    .build(callback)
            } catch (e: Exception) {
                uiState.update {
                    it.copy(
                        isResolving = false,
                        isBuffering = false,
                        showControls = true,
                        errorMessage = "ClearKey DRM init failed: ${e.localizedMessage ?: e.javaClass.simpleName}",
                    )
                }
                return
            }
        } else {
            null
        }

        if (drmSessionManager != null) {
            mediaSourceFactory.setDrmSessionManagerProvider { drmSessionManager }
        }

        val mediaItem = MediaItem.Builder()
            .setUri(config.streamUrl)
            .setMimeType(config.mimeType)
            .build()

        val mediaSource = mediaSourceFactory.createMediaSource(mediaItem)
        player.setMediaSource(mediaSource)
        player.prepare()
        player.playWhenReady = true
    }

    private fun scheduleAutoRefresh(channel: Channel) {
        autoRefreshJob?.cancel()
        autoRefreshJob = lifecycleScope.launch {
            val totalSeconds = (HybridStreamResolver.JIO_AUTO_REFRESH_INTERVAL_MS / 1000L).toInt()
            while (isActive) {
                for (remaining in totalSeconds downTo 1) {
                    uiState.update { it.copy(nextRefreshSeconds = remaining, autoRefreshActive = true) }
                    delay(1000L)
                }
                val outcome = runCatching {
                    hybridResolver.runHybridAutomation(channel)
                }.getOrNull()

                if (outcome is StreamResolutionOutcome.Success) {
                    val refreshed = outcome.config
                    val previousUrl = currentResolvedConfig?.streamUrl
                    requestContext = StreamRequestContext(
                        activeCookie = refreshed.activeCookie,
                        provider = refreshed.provider,
                        customUserAgent = refreshed.customUserAgent,
                        customReferer = refreshed.customReferer,
                        customOrigin = refreshed.customOrigin,
                    )
                    currentResolvedConfig = refreshed
                    if (refreshed.streamUrl != previousUrl ||
                        refreshed.clearKeyPayloadJson != null
                    ) {
                        initOrRefreshPlayback(refreshed)
                    }
                }
            }
        }
    }

    private fun loadChannelListFromApi() {
        val cached = channelRepository.getCachedChannels()
        if (cached.isNotEmpty()) {
            updateChannelListState(cached)
        }
        lifecycleScope.launch {
            val fresh = channelRepository.loadChannelListFromApi()
            if (fresh.isNotEmpty()) {
                updateChannelListState(fresh)
            }
        }
    }

    private fun updateChannelListState(channels: List<Channel>) {
        uiState.update { state ->
            val idx = channels.indexOfFirst {
                (state.currentChannel.id.isNotBlank() && it.id == state.currentChannel.id) ||
                    (state.currentChannel.url.isNotBlank() && it.url == state.currentChannel.url) ||
                    it.name.equals(state.currentChannel.name, ignoreCase = true)
            }
            state.copy(channelList = channels, currentIndex = idx)
        }
    }

    private fun switchToChannel(channel: Channel) {
        exoPlayer?.stop()
        midStreamRetryAttempted = false
        val list = uiState.value.channelList
        val idx = list.indexOfFirst { it.stableKey == channel.stableKey }
        uiState.update {
            it.copy(
                currentChannel = channel,
                currentIndex = idx,
                videoQualities = emptyList(),
                audioTracks = emptyList(),
            )
        }
        runHybridAutomation(channel, isSilentRefresh = false)
    }

    private fun switchByOffset(offset: Int) {
        val list = uiState.value.channelList
        if (list.size <= 1) return
        val currentIdx = uiState.value.currentIndex.takeIf { it in list.indices } ?: 0
        val nextIdx = (currentIdx + offset + list.size) % list.size
        switchToChannel(list[nextIdx])
    }

    private fun togglePlayPause() {
        val player = exoPlayer ?: return
        if (player.isPlaying) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
                player.prepare()
            }
            player.play()
        }
    }

    private fun toggleMute() {
        val player = exoPlayer ?: return
        val nextMuted = !uiState.value.isMuted
        player.volume = if (nextMuted) 0f else 1f
        uiState.update { it.copy(isMuted = nextMuted) }
    }

    private fun cycleAspectRatio() {
        val modes = AspectMode.entries
        val nextIdx = (modes.indexOf(uiState.value.aspectMode) + 1) % modes.size
        val nextMode = modes[nextIdx]
        uiState.update { it.copy(aspectMode = nextMode) }
        playerView?.resizeMode = aspectModeToResizeMode(nextMode)
    }

    private fun toggleScreenOrientation() {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        requestedOrientation = if (isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private fun refreshTrackOptions() {
        val player = exoPlayer ?: return
        val tracks = player.currentTracks
        val hasVideoOverride = player.trackSelectionParameters.overrides.values.any {
            it.type == C.TRACK_TYPE_VIDEO
        }

        val videoList = mutableListOf(
            VideoQualityOption(
                id = "auto",
                label = getString(R.string.label_auto_quality),
                bitrateKbps = Int.MAX_VALUE,
                trackGroup = null,
                trackIndex = -1,
                isSelected = !hasVideoOverride,
            )
        )
        val audioList = mutableListOf<AudioTrackOption>()

        for (group in tracks.groups) {
            if (group.type == C.TRACK_TYPE_VIDEO) {
                for (i in 0 until group.length) {
                    if (!group.isTrackSupported(i, /* allowExceedsCapabilities = */ true)) continue
                    val fmt = group.getTrackFormat(i)
                    val height = fmt.height
                    val bitrateKbps = if (fmt.bitrate > 0) fmt.bitrate / 1000 else 0
                    val label = buildString {
                        if (height > 0) append("${height}p") else append("Video ${i + 1}")
                        if (bitrateKbps > 0) append(" • ${bitrateKbps} kbps")
                    }
                    videoList.add(
                        VideoQualityOption(
                            id = "${group.mediaTrackGroup.id}_$i",
                            label = label,
                            bitrateKbps = bitrateKbps,
                            trackGroup = group.mediaTrackGroup,
                            trackIndex = i,
                            isSelected = hasVideoOverride && group.isTrackSelected(i),
                        )
                    )
                }
            } else if (group.type == C.TRACK_TYPE_AUDIO) {
                for (i in 0 until group.length) {
                    if (!group.isTrackSupported(i)) continue
                    val fmt = group.getTrackFormat(i)
                    val lang = fmt.language?.uppercase() ?: "UND"
                    val label = fmt.label?.takeIf { it.isNotBlank() }
                        ?: "Audio $lang"
                    audioList.add(
                        AudioTrackOption(
                            id = "${group.mediaTrackGroup.id}_$i",
                            label = label,
                            trackGroup = group.mediaTrackGroup,
                            trackIndex = i,
                            isSelected = group.isTrackSelected(i),
                        )
                    )
                }
            }
        }

        val sortedVideos = listOf(videoList.first()) +
            videoList.drop(1).distinctBy { it.label }.sortedByDescending { it.bitrateKbps }

        uiState.update {
            it.copy(
                videoQualities = sortedVideos,
                audioTracks = audioList,
            )
        }
    }

    private fun applyVideoQuality(option: VideoQualityOption) {
        val player = exoPlayer ?: return
        val builder = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        if (option.trackGroup != null && option.trackIndex >= 0) {
            builder.addOverride(TrackSelectionOverride(option.trackGroup, option.trackIndex))
        }
        player.trackSelectionParameters = builder.build()
        refreshTrackOptions()
    }

    private fun applyAudioTrack(option: AudioTrackOption) {
        val player = exoPlayer ?: return
        val builder = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .addOverride(TrackSelectionOverride(option.trackGroup, option.trackIndex))
        player.trackSelectionParameters = builder.build()
        refreshTrackOptions()
    }

    private fun aspectModeToResizeMode(mode: AspectMode): Int = when (mode) {
        AspectMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        AspectMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
        AspectMode.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    }

    private fun applyImmersiveSystemBars() {
        runCatching {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}
