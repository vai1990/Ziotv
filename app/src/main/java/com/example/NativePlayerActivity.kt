package com.example

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.media.MediaDrm
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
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
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.example.player.AspectMode
import com.example.player.AudioTrackOption
import com.example.player.PlayerOverlayScreen
import com.example.player.PlayerUiState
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
import java.nio.charset.StandardCharsets

@OptIn(UnstableApi::class)
class NativePlayerActivity : ComponentActivity() {

    private var exoPlayer: ExoPlayer? = null
    private var playerView: PlayerView? = null

    @Volatile
    private var requestContext: StreamRequestContext = StreamRequestContext()

    private val sessionCookieJar = SessionCookieJar()
    private lateinit var playbackOkHttpClient: OkHttpClient
    private lateinit var hybridResolver: HybridStreamResolver
    private lateinit var channelRepository: ChannelRepository

    private var automationJob: Job? = null
    private var autoRefreshJob: Job? = null
    private var currentResolvedConfig: ResolvedStreamConfig? = null
    private var midStreamRetryAttempted: Boolean = false

    private val uiState = MutableStateFlow(PlayerUiState())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        LegacyTlsHelper.init(this)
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

        setContent {
            val state by uiState.collectAsStateWithLifecycle()

            LaunchedEffect(state.showControls, state.isPlaying, state.showChannelDrawer, state.showTrackSheet) {
                if (state.showControls && state.isPlaying && !state.showChannelDrawer && !state.showTrackSheet) {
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
                    videoSurface = {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                val view = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                                    LayoutInflater.from(ctx)
                                        .inflate(R.layout.player_view_texture, null, false) as PlayerView
                                } else {
                                    PlayerView(ctx)
                                }
                                view.apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                    )
                                    useController = false
                                    keepScreenOn = true
                                    setShutterBackgroundColor(AndroidColor.BLACK)
                                    resizeMode = aspectModeToResizeMode(state.aspectMode)
                                    player = exoPlayer
                                    playerView = this
                                }
                            },
                            update = { view ->
                                if (view.player !== exoPlayer) {
                                    view.player = exoPlayer
                                }
                                view.resizeMode = aspectModeToResizeMode(state.aspectMode)
                            },
                        )
                    },
                    onToggleControls = {
                        uiState.update { it.copy(showControls = !it.showControls) }
                    },
                    onBack = { finish() },
                    onPlayPause = { togglePlayPause() },
                    onPrevChannel = { switchByOffset(-1) },
                    onNextChannel = { switchByOffset(+1) },
                    onRetry = {
                        midStreamRetryAttempted = false
                        runHybridAutomation(uiState.value.currentChannel, isSilentRefresh = false)
                    },
                    onRefreshStream = {
                        midStreamRetryAttempted = false
                        runHybridAutomation(uiState.value.currentChannel, isSilentRefresh = false)
                    },
                    onToggleMute = { toggleMute() },
                    onCycleAspectRatio = { cycleAspectRatio() },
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
        sessionCookieJar.clear()
        playerView?.player = null
        playerView = null
        exoPlayer?.release()
        exoPlayer = null
    }

    private fun createPlayer() {
        if (exoPlayer != null) return
        val dataSourceFactory = OkHttpDataSource.Factory(playbackOkHttpClient)
            .setUserAgent(null)
        val defaultMediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)

        // Enable decoder fallback so Fire TV Stick 2nd Gen (MediaTek MT8127 / API 22)
        // never fails when a live channel uses an H.264/HEVC profile unsupported by HW codec.
        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)

        val trackSelector = DefaultTrackSelector(this).apply {
            val paramsBuilder = buildUponParameters()
                .setExceedRendererCapabilitiesIfNecessary(true)
                .setExceedVideoConstraintsIfNecessary(true)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                paramsBuilder.setMaxVideoSize(1920, 1080)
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
            }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    uiState.update { it.copy(isBuffering = true, errorMessage = null) }
                }
                Player.STATE_READY -> {
                    midStreamRetryAttempted = false
                    uiState.update {
                        it.copy(
                            isBuffering = false,
                            isResolving = false,
                            isPlaying = exoPlayer?.isPlaying == true,
                            errorMessage = null,
                        )
                    }
                    refreshTrackOptions()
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
            val httpError = findHttpResponseCodeException(error)
            val responseCode = httpError?.responseCode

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
                else -> error.cause?.localizedMessage
                    ?: error.errorCodeName
                    ?: getString(R.string.error_playback_failed)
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

        val okHttpDataSourceFactory = OkHttpDataSource.Factory(playbackOkHttpClient)
            .setUserAgent(null)
        val mediaSourceFactory = DefaultMediaSourceFactory(okHttpDataSourceFactory)

        val isDash = config.mimeType == MimeTypes.APPLICATION_MPD
        val needsClearKey = isDash && (config.licenseUrl.isNotBlank() || !config.clearKeyPayloadJson.isNullOrBlank())
        val clearKeyUuid = if (needsClearKey) resolveSupportedClearKeyUuid() else null
        val useMultiSession = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

        val drmSessionManager: DefaultDrmSessionManager? = if (needsClearKey && clearKeyUuid != null) {
            runCatching {
                when {
                    config.licenseUrl.isNotBlank() -> {
                        val callback = HttpMediaDrmCallback(config.licenseUrl, okHttpDataSourceFactory)
                        DefaultDrmSessionManager.Builder()
                            .setUuidAndExoMediaDrmProvider(clearKeyUuid, FrameworkMediaDrm.DEFAULT_PROVIDER)
                            .setMultiSession(useMultiSession)
                            .setPlayClearSamplesWithoutKeys(true)
                            .build(callback)
                    }
                    !config.clearKeyPayloadJson.isNullOrBlank() -> {
                        val payloadBytes = config.clearKeyPayloadJson.toByteArray(StandardCharsets.UTF_8)
                        val callback = LocalMediaDrmCallback(payloadBytes)
                        DefaultDrmSessionManager.Builder()
                            .setUuidAndExoMediaDrmProvider(clearKeyUuid, FrameworkMediaDrm.DEFAULT_PROVIDER)
                            .setMultiSession(useMultiSession)
                            .setPlayClearSamplesWithoutKeys(true)
                            .build(callback)
                    }
                    else -> null
                }
            }.getOrNull()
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

    private fun resolveSupportedClearKeyUuid(): java.util.UUID? {
        return when {
            runCatching { MediaDrm.isCryptoSchemeSupported(C.CLEARKEY_UUID) }.getOrDefault(false) ->
                C.CLEARKEY_UUID
            runCatching { MediaDrm.isCryptoSchemeSupported(C.COMMON_PSSH_UUID) }.getOrDefault(false) ->
                C.COMMON_PSSH_UUID
            else -> null
        }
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
                    if (!group.isTrackSupported(i)) continue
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
