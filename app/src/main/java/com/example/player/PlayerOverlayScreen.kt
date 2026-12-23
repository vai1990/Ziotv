package com.example.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.stream.Channel
import com.example.ui.theme.BroadcastCyan
import com.example.ui.theme.ElectricCrimson
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianOutline
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceHigh
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VistaarInk
import com.example.ui.theme.VistaarLive
import com.example.ui.theme.VistaarText

@Composable
fun PlayerOverlayScreen(
    state: PlayerUiState,
    onToggleControls: () -> Unit,
    onBack: () -> Unit,
    onPlayPause: () -> Unit,
    onPrevChannel: () -> Unit,
    onNextChannel: () -> Unit,
    onRetry: () -> Unit,
    onRefreshStream: () -> Unit,
    onToggleMute: () -> Unit,
    onCycleAspectRatio: () -> Unit,
    onToggleSurfaceMode: () -> Unit,
    onToggleLock: () -> Unit,
    onToggleOrientation: () -> Unit,
    onOpenChannelDrawer: () -> Unit,
    onCloseChannelDrawer: () -> Unit,
    onSelectChannel: (Channel) -> Unit,
    onOpenTrackSheet: () -> Unit,
    onCloseTrackSheet: () -> Unit,
    onSelectVideoQuality: (VideoQualityOption) -> Unit,
    onSelectAudioTrack: (AudioTrackOption) -> Unit,
) {
    // Transparent root so native SurfaceView / TextureView underneath renders unobstructed on API 22+
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent),
    ) {
        // Tap interceptor layer to toggle controls
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onToggleControls,
                )
                .testTag("player_tap_surface"),
        )

        // Always show live status pill until first real video frame renders (never a silent black void)
        if ((state.isResolving || state.isBuffering || !state.firstFrameRendered) && state.errorMessage == null) {
            val pillText = when {
                state.isResolving -> state.statusText.ifBlank { stringResource(R.string.status_resolving_stream) }
                state.isBuffering -> state.statusText.ifBlank { stringResource(R.string.status_buffering) }
                !state.firstFrameRendered -> state.statusText.ifBlank { stringResource(R.string.status_waiting_video) }
                else -> stringResource(R.string.status_buffering)
            }
            LoadingStatusPill(
                statusText = pillText,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Playback Error Overlay
        if (state.errorMessage != null) {
            ErrorOverlayCard(
                channelName = state.currentChannel.name,
                errorMessage = state.errorMessage,
                hasNextChannel = state.channelList.size > 1,
                onRetry = onRetry,
                onNextChannel = onNextChannel,
                onOpenChannels = onOpenChannelDrawer,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // Locked Controls Mode
        AnimatedVisibility(
            visible = state.isLocked && state.showControls,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
            modifier = Modifier
                .align(Alignment.CenterStart)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(start = 20.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = ObsidianSurface.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, ObsidianOutline),
                modifier = Modifier
                    .clickable(onClick = onToggleLock)
                    .testTag("unlock_controls_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = stringResource(R.string.cd_unlock_controls),
                        tint = ElectricCrimson,
                        modifier = Modifier.size(20.dp),
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.label_controls_locked),
                            style = MaterialTheme.typography.labelLarge,
                            color = TextPrimary,
                        )
                        Text(
                            text = stringResource(R.string.label_tap_to_unlock),
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary,
                        )
                    }
                }
            }
        }

        // Main Unlocked Player HUD
        AnimatedVisibility(
            visible = !state.isLocked && state.showControls && !state.showChannelDrawer && !state.showTrackSheet,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(200)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top Scrim + Top Bar
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.84f), Color.Transparent)
                            )
                        )
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        HudIconButton(
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back),
                            testTag = "player_back_button",
                            onClick = onBack,
                        )

                        if (state.currentChannel.logo.isNotBlank()) {
                            AsyncImage(
                                model = state.currentChannel.logo,
                                contentDescription = stringResource(R.string.cd_channel_logo),
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(Color.White.copy(alpha = 0.94f))
                                    .padding(4.dp),
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = state.currentChannel.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                LivePulseBadge()
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(top = 2.dp),
                            ) {
                                Text(
                                    text = state.currentChannel.cat,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary,
                                    maxLines = 1,
                                )
                                if (state.formatBadge.isNotBlank()) {
                                    TechChip(label = state.formatBadge, tint = BroadcastCyan)
                                }
                                if (state.drmBadge.isNotBlank()) {
                                    TechChip(label = state.drmBadge, tint = Color(0xFFC084FC))
                                }
                                if (state.videoResolution.isNotBlank()) {
                                    TechChip(label = state.videoResolution, tint = EmeraldLive)
                                }
                            }
                        }

                        HudIconButton(
                            icon = Icons.Filled.HighQuality,
                            contentDescription = stringResource(R.string.cd_audio_quality),
                            testTag = "player_tracks_button",
                            onClick = onOpenTrackSheet,
                        )
                        HudIconButton(
                            icon = Icons.Filled.LiveTv,
                            contentDescription = stringResource(R.string.cd_channels_drawer),
                            testTag = "player_channels_button",
                            onClick = onOpenChannelDrawer,
                        )
                    }
                }

                // Center Transport Controls (shown when not showing error card)
                if (state.errorMessage == null && !state.isResolving) {
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                    ) {
                        TransportButton(
                            icon = Icons.Filled.SkipPrevious,
                            contentDescription = stringResource(R.string.cd_previous_channel),
                            enabled = state.channelList.size > 1,
                            testTag = "player_prev_channel_button",
                            onClick = onPrevChannel,
                        )

                        Surface(
                            shape = CircleShape,
                            color = VistaarText,
                            shadowElevation = 12.dp,
                            modifier = Modifier
                                .size(64.dp)
                                .clickable(onClick = onPlayPause)
                                .testTag("player_play_pause_button"),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = stringResource(R.string.cd_play_pause),
                                    tint = VistaarInk,
                                    modifier = Modifier.size(34.dp),
                                )
                            }
                        }

                        TransportButton(
                            icon = Icons.Filled.SkipNext,
                            contentDescription = stringResource(R.string.cd_next_channel),
                            enabled = state.channelList.size > 1,
                            testTag = "player_next_channel_button",
                            onClick = onNextChannel,
                        )
                    }
                }

                // Bottom Scrim + Controls Bar
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.88f))
                            )
                        )
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            if (state.autoRefreshActive) {
                                val min = state.nextRefreshSeconds / 60
                                val sec = state.nextRefreshSeconds % 60
                                val countdown = "%d:%02d".format(min, sec)
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = EmeraldLive.copy(alpha = 0.16f),
                                    border = BorderStroke(1.dp, EmeraldLive.copy(alpha = 0.35f)),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Sync,
                                            contentDescription = null,
                                            tint = EmeraldLive,
                                            modifier = Modifier.size(13.dp),
                                        )
                                        Text(
                                            text = "TOKEN $countdown",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = EmeraldLive,
                                        )
                                    }
                                }
                            } else if (state.sourceLabel.isNotBlank()) {
                                TechChip(label = state.sourceLabel, tint = TextSecondary)
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            HudIconButton(
                                icon = Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.cd_refresh_stream),
                                testTag = "player_refresh_button",
                                onClick = onRefreshStream,
                            )
                            HudIconButton(
                                icon = if (state.isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = stringResource(R.string.cd_mute_toggle),
                                testTag = "player_mute_button",
                                onClick = onToggleMute,
                            )
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = ObsidianSurface.copy(alpha = 0.72f),
                                border = BorderStroke(1.dp, BroadcastCyan.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clickable(onClick = onToggleSurfaceMode)
                                    .testTag("player_surface_button"),
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = state.surfaceMode.shortLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = BroadcastCyan,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = ObsidianSurface.copy(alpha = 0.72f),
                                border = BorderStroke(1.dp, ObsidianOutline.copy(alpha = 0.7f)),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .clickable(onClick = onCycleAspectRatio)
                                    .testTag("player_aspect_button"),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.AspectRatio,
                                        contentDescription = stringResource(R.string.cd_aspect_ratio),
                                        tint = TextPrimary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = state.aspectMode.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextPrimary,
                                    )
                                }
                            }
                            HudIconButton(
                                icon = Icons.Filled.LockOpen,
                                contentDescription = stringResource(R.string.cd_lock_controls),
                                testTag = "player_lock_button",
                                onClick = onToggleLock,
                            )
                            HudIconButton(
                                icon = Icons.Filled.ScreenRotation,
                                contentDescription = stringResource(R.string.cd_rotate_screen),
                                testTag = "player_rotate_button",
                                onClick = onToggleOrientation,
                            )
                        }
                    }
                }
            }
        }

        // Slide-over Channel Switcher Drawer
        AnimatedVisibility(
            visible = state.showChannelDrawer,
            enter = slideInHorizontally(initialOffsetX = { it }) + fadeIn(tween(180)),
            exit = slideOutHorizontally(targetOffsetX = { it }) + fadeOut(tween(180)),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            ChannelSwitcherDrawer(
                channels = state.channelList,
                currentChannel = state.currentChannel,
                onSelectChannel = onSelectChannel,
                onClose = onCloseChannelDrawer,
            )
        }

        // Video Quality & Audio Track Selector Sheet
        AnimatedVisibility(
            visible = state.showTrackSheet,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize(),
        ) {
            TrackSelectorOverlay(
                videoQualities = state.videoQualities,
                audioTracks = state.audioTracks,
                onSelectVideo = onSelectVideoQuality,
                onSelectAudio = onSelectAudioTrack,
                onDismiss = onCloseTrackSheet,
            )
        }
    }
}

@Composable
private fun LivePulseBadge() {
    val transition = rememberInfiniteTransition(label = "livePulse")
    val pulseAlpha by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "pulseAlpha",
    )
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = VistaarLive,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .alpha(pulseAlpha)
                    .clip(CircleShape)
                    .background(Color.White),
            )
            Text(
                text = stringResource(R.string.label_live),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                fontWeight = FontWeight.ExtraBold,
            )
        }
    }
}

@Composable
private fun TechChip(label: String, tint: Color) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.32f)),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun HudIconButton(
    icon: ImageVector,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag(testTag),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = TextPrimary,
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
private fun TransportButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = ObsidianSurface.copy(alpha = if (enabled) 0.78f else 0.35f),
        border = BorderStroke(1.dp, ObsidianOutline.copy(alpha = if (enabled) 0.8f else 0.3f)),
        modifier = Modifier
            .size(50.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(testTag),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) TextPrimary else TextSecondary.copy(alpha = 0.4f),
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

@Composable
private fun LoadingStatusPill(
    statusText: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = ObsidianSurface.copy(alpha = 0.9f),
        border = BorderStroke(1.dp, BroadcastCyan.copy(alpha = 0.35f)),
        modifier = modifier.testTag("player_loading_pill"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(
                color = BroadcastCyan,
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelLarge,
                color = TextPrimary,
            )
        }
    }
}

@Composable
private fun ErrorOverlayCard(
    channelName: String,
    errorMessage: String,
    hasNextChannel: Boolean,
    onRetry: () -> Unit,
    onNextChannel: () -> Unit,
    onOpenChannels: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = ObsidianSurfaceHigh.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
        modifier = modifier
            .widthIn(max = 460.dp)
            .padding(horizontal = 24.dp)
            .testTag("player_error_card"),
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.ErrorOutline,
                contentDescription = null,
                tint = VistaarLive,
                modifier = Modifier.size(36.dp),
            )
            Text(
                text = channelName,
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 6.dp),
            ) {
                Button(
                    onClick = onRetry,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VistaarText,
                        contentColor = VistaarInk,
                    ),
                    modifier = Modifier.testTag("player_retry_button"),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.label_retry), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
                if (hasNextChannel) {
                    Button(
                        onClick = onNextChannel,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White.copy(alpha = 0.14f),
                            contentColor = TextPrimary,
                        ),
                        modifier = Modifier.testTag("player_error_next_button"),
                    ) {
                        Icon(Icons.Filled.SkipNext, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.label_next), maxLines = 1, softWrap = false)
                    }
                }
                Button(
                    onClick = onOpenChannels,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White.copy(alpha = 0.14f),
                        contentColor = TextPrimary,
                    ),
                    modifier = Modifier.testTag("player_error_channels_button"),
                ) {
                    Text(stringResource(R.string.label_channels), maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun ChannelSwitcherDrawer(
    channels: List<Channel>,
    currentChannel: Channel,
    onSelectChannel: (Channel) -> Unit,
    onClose: () -> Unit,
) {
    var search by remember { mutableStateOf("") }
    var selectedCat by remember { mutableStateOf("All") }

    val categories = remember(channels) {
        listOf("All") + channels.map { it.cat }.distinct().sorted()
    }

    val filtered = remember(channels, search, selectedCat) {
        val q = search.trim().lowercase()
        channels.filter { ch ->
            val catOk = selectedCat == "All" || ch.cat == selectedCat
            val queryOk = q.isEmpty() || ch.name.lowercase().contains(q) || ch.cat.lowercase().contains(q)
            catOk && queryOk
        }
    }

    Surface(
        color = ObsidianBg.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, ObsidianOutline),
        modifier = Modifier
            .fillMaxHeight()
            .widthIn(min = 290.dp, max = 380.dp)
            .fillMaxWidth(0.82f)
            .testTag("channel_switcher_drawer"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.label_channels),
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                    )
                    Text(
                        text = "${filtered.size} / ${channels.size} live",
                        style = MaterialTheme.typography.labelSmall,
                        color = BroadcastCyan,
                    )
                }
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.testTag("close_channel_drawer_button"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.cd_close_drawer),
                        tint = TextPrimary,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = {
                    Text(
                        text = stringResource(R.string.label_search_channels),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                },
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = TextSecondary)
                },
                trailingIcon = {
                    if (search.isNotEmpty()) {
                        IconButton(onClick = { search = "" }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.cd_search_clear),
                                tint = TextSecondary,
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = ObsidianSurface,
                    unfocusedContainerColor = ObsidianSurface,
                    focusedBorderColor = BroadcastCyan,
                    unfocusedBorderColor = ObsidianOutline,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("drawer_search_input"),
            )

            Spacer(Modifier.height(10.dp))

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                items(categories) { cat ->
                    val isSelected = selectedCat == cat
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isSelected) ElectricCrimson else ObsidianSurface,
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) ElectricCrimson else ObsidianOutline,
                        ),
                        modifier = Modifier.clickable { selectedCat = cat },
                    ) {
                        Text(
                            text = cat,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isSelected) Color.White else TextSecondary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.status_no_channels),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary,
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(filtered, key = { it.stableKey + it.url }) { ch ->
                        val isActive = ch.stableKey == currentChannel.stableKey
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isActive) ObsidianSurfaceHigh else ObsidianSurface)
                                .border(
                                    width = 1.dp,
                                    color = if (isActive) BroadcastCyan else ObsidianOutline.copy(alpha = 0.6f),
                                    shape = RoundedCornerShape(12.dp),
                                )
                                .clickable { onSelectChannel(ch) }
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (ch.logo.isNotBlank()) {
                                AsyncImage(
                                    model = ch.logo,
                                    contentDescription = ch.name,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.White.copy(alpha = 0.94f))
                                        .padding(4.dp),
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(ObsidianSurfaceHigh),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = ch.name.take(2).uppercase(),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = BroadcastCyan,
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = ch.name,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = ch.cat,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary,
                                    maxLines = 1,
                                )
                            }
                            if (isActive) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(ElectricCrimson),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackSelectorOverlay(
    videoQualities: List<VideoQualityOption>,
    audioTracks: List<AudioTrackOption>,
    onSelectVideo: (VideoQualityOption) -> Unit,
    onSelectAudio: (AudioTrackOption) -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.65f))
            .clickable(onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = ObsidianSurface,
            border = BorderStroke(1.dp, ObsidianOutline),
            modifier = Modifier
                .widthIn(min = 280.dp, max = 420.dp)
                .padding(24.dp)
                .clickable(enabled = false, onClick = {})
                .testTag("track_selector_dialog"),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.label_tracks_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary,
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.label_close), tint = TextPrimary)
                    }
                }

                Text(
                    text = stringResource(R.string.label_video_quality),
                    style = MaterialTheme.typography.labelMedium,
                    color = BroadcastCyan,
                )

                LazyColumn(
                    modifier = Modifier.height(if (videoQualities.size > 4) 170.dp else (videoQualities.size.coerceAtLeast(1) * 44).dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(videoQualities, key = { it.id }) { option ->
                        TrackOptionRow(
                            label = option.label,
                            isSelected = option.isSelected,
                            onClick = { onSelectVideo(option) },
                        )
                    }
                }

                if (audioTracks.isNotEmpty()) {
                    HorizontalDivider(color = ObsidianOutline)
                    Text(
                        text = stringResource(R.string.label_audio_tracks),
                        style = MaterialTheme.typography.labelMedium,
                        color = BroadcastCyan,
                    )
                    LazyColumn(
                        modifier = Modifier.height(if (audioTracks.size > 3) 132.dp else (audioTracks.size * 44).dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(audioTracks, key = { it.id }) { option ->
                            TrackOptionRow(
                                label = option.label,
                                isSelected = option.isSelected,
                                onClick = { onSelectAudio(option) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackOptionRow(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (isSelected) ObsidianSurfaceHigh else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (isSelected) BroadcastCyan else TextPrimary,
        )
        if (isSelected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = BroadcastCyan,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
