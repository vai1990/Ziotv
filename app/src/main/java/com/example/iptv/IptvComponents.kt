package com.example.iptv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.R
import com.example.stream.Channel
import com.example.stream.EpgNowNext
import com.example.stream.EpgProgram
import com.example.ui.theme.AmberSignal
import com.example.ui.theme.BroadcastCyan
import com.example.ui.theme.ElectricCrimson
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianOutline
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceBright
import com.example.ui.theme.ObsidianSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.update.AppUpdateInfo
import java.util.Locale

private val IptvLiveRed = Color(0xFFFF3B4E)
private val IptvGoldStar = Color(0xFFF5B938)
private val IptvRowBg = Color(0xFF131C2E)
private val IptvRowFocused = Color(0xFF1D2E4F)

@Composable
fun IptvChannelLogo(
    logoUrl: String,
    channelName: String,
    size: Dp = 44.dp,
    cornerRadius: Dp = 9.dp,
) {
    val monogram = remember(channelName) {
        val words = channelName.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        when {
            words.size >= 2 -> "${words[0].first()}${words[1].first()}".uppercase(Locale.US)
            channelName.length >= 2 -> channelName.take(2).uppercase(Locale.US)
            else -> "TV"
        }
    }
    var loadFailed by remember(logoUrl) { mutableStateOf(false) }

    if (logoUrl.isNotBlank() && !loadFailed) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(cornerRadius))
                .background(Color.White)
                .padding(4.dp),
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(logoUrl)
                    .crossfade(false)
                    .build(),
                contentDescription = channelName,
                contentScale = ContentScale.Fit,
                onError = { loadFailed = true },
                modifier = Modifier.fillMaxSize(),
            )
        }
    } else {
        Box(
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(cornerRadius))
                .background(ObsidianSurfaceBright)
                .border(1.dp, ObsidianOutline, RoundedCornerShape(cornerRadius)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = monogram,
                color = ElectricCrimson,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun IptvGroupSidebar(
    state: IptvUiState,
    onSelectAll: () -> Unit,
    onSelectFavorites: () -> Unit,
    onSelectRecents: () -> Unit,
    onSelectCategory: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier
            .fillMaxHeight()
            .background(ObsidianSurface)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        item(key = "hdr_playlist") {
            Text(
                text = "IPTV PLAYLIST",
                color = TextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.9.sp,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }

        item(key = "grp_all") {
            val active = (state.activeTab == IptvTab.CHANNELS || state.activeTab == IptvTab.TV_GUIDE) &&
                state.selectedCategory == "All"
            IptvGroupRow(
                label = "All Channels",
                count = state.allChannels.size,
                isActive = active,
                onClick = onSelectAll,
                testTag = "group_all",
            )
        }

        item(key = "grp_fav") {
            IptvGroupRow(
                label = "★ Favorites",
                count = state.favoriteKeys.size,
                isActive = state.activeTab == IptvTab.FAVORITES,
                onClick = onSelectFavorites,
                testTag = "group_favorites",
            )
        }

        item(key = "grp_recents") {
            IptvGroupRow(
                label = "◷ Recently Watched",
                count = state.recentKeys.size,
                isActive = state.activeTab == IptvTab.RECENTS,
                onClick = onSelectRecents,
                testTag = "group_recents",
            )
        }

        item(key = "grp_divider") {
            HorizontalDivider(
                color = ObsidianOutline.copy(alpha = 0.45f),
                modifier = Modifier.padding(vertical = 7.dp, horizontal = 4.dp),
            )
            Text(
                text = "GROUPS (${state.groups.size})",
                color = TextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 0.9.sp,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }

        items(state.groups, key = { "cat_${it.name}" }) { grp ->
            val active = (state.activeTab == IptvTab.CHANNELS || state.activeTab == IptvTab.TV_GUIDE) &&
                state.selectedCategory == grp.name
            IptvGroupRow(
                label = grp.name,
                count = grp.count,
                isActive = active,
                onClick = { onSelectCategory(grp.name) },
                testTag = "group_${grp.name.lowercase(Locale.US)}",
            )
        }
    }
}

@Composable
private fun IptvGroupRow(
    label: String,
    count: Int,
    isActive: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val shape = RoundedCornerShape(8.dp)
    val bgBrush = when {
        isFocused -> Brush.horizontalGradient(listOf(BroadcastCyan.copy(alpha = 0.55f), ElectricCrimson.copy(alpha = 0.28f)))
        isActive -> Brush.horizontalGradient(listOf(BroadcastCyan.copy(alpha = 0.38f), ElectricCrimson.copy(alpha = 0.14f)))
        else -> Brush.horizontalGradient(listOf(Color.Transparent, Color.Transparent))
    }
    val borderColor = when {
        isFocused -> ElectricCrimson
        isActive -> ElectricCrimson.copy(alpha = 0.55f)
        else -> Color.Transparent
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
            .clip(shape)
            .background(bgBrush, shape)
            .border(if (isFocused) 2.dp else 1.dp, borderColor, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = if (isActive || isFocused) TextPrimary else TextSecondary,
            fontSize = 12.5.sp,
            fontWeight = if (isActive || isFocused) FontWeight.ExtraBold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 6.dp),
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(if (isActive || isFocused) ElectricCrimson else ObsidianSurfaceBright)
                .padding(horizontal = 7.dp, vertical = 2.dp),
        ) {
            Text(
                text = count.toString(),
                color = if (isActive || isFocused) Color(0xFF041422) else TextSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                fontFamily = JetBrainsMonoFontFamily,
            )
        }
    }
}

@Composable
fun IptvChannelRow(
    item: NumberedChannel,
    epg: EpgNowNext?,
    isFavorite: Boolean,
    isSelected: Boolean,
    isWide: Boolean,
    onFocused: () -> Unit,
    onPlay: () -> Unit,
    onOpenEpg: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val ch = item.channel
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    LaunchedEffect(isFocused) {
        if (isFocused) onFocused()
    }
    val shape = RoundedCornerShape(10.dp)
    val isHd = remember(ch.name) { ch.name.uppercase(Locale.US).contains("HD") }
    val progress = remember(epg) {
        if (epg != null) IptvViewModel.calcProgressFraction(epg.startEpochMs, epg.endEpochMs) else 0f
    }

    val bgColor = when {
        isFocused -> IptvRowFocused
        isSelected && isWide -> ObsidianSurfaceBright
        else -> IptvRowBg
    }
    val borderColor = when {
        isFocused -> ElectricCrimson
        isSelected && isWide -> ElectricCrimson.copy(alpha = 0.6f)
        else -> ObsidianOutline.copy(alpha = 0.4f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("channel_row_${item.number}")
            .clip(shape)
            .background(bgColor, shape)
            .border(if (isFocused) 2.dp else 1.dp, borderColor, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onPlay,
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Channel Number (001, 002...)
        Text(
            text = IptvViewModel.padChannelNumber(item.number),
            color = if (isFocused || (isSelected && isWide)) ElectricCrimson else TextMuted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.ExtraBold,
            fontFamily = JetBrainsMonoFontFamily,
            modifier = Modifier.width(34.dp),
        )

        IptvChannelLogo(logoUrl = ch.logo, channelName = ch.name, size = 42.dp)

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = ch.name,
                    color = TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isHd) {
                    Spacer(modifier = Modifier.width(5.dp))
                    SmallPillTag(
                        text = "HD",
                        bg = BroadcastCyan.copy(alpha = 0.35f),
                        border = BroadcastCyan.copy(alpha = 0.65f),
                        fg = Color(0xFF93C5FD),
                    )
                }
                Spacer(modifier = Modifier.width(5.dp))
                SmallPillTag(
                    text = "LIVE",
                    bg = IptvLiveRed.copy(alpha = 0.22f),
                    border = IptvLiveRed.copy(alpha = 0.6f),
                    fg = Color(0xFFFF7A87),
                )
            }

            Spacer(modifier = Modifier.height(2.dp))

            val showText = epg?.title?.takeIf { it.isNotBlank() }
                ?: buildString {
                    append(ch.cat.ifBlank { "Live TV" })
                    val lang = IptvViewModel.formatLangLabel(ch.language)
                    if (lang.isNotEmpty()) append(" • $lang")
                }
            Text(
                text = showText,
                color = Color(0xFFCBD5E1),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val slotText = if (epg != null && epg.startLabel.isNotBlank()) {
                    "${epg.startLabel} – ${epg.endLabel}"
                } else {
                    "Live Broadcast"
                }
                Text(
                    text = slotText,
                    color = TextSecondary,
                    fontSize = 10.sp,
                    maxLines = 1,
                )
                if (progress > 0f) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(3.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(ObsidianOutline.copy(alpha = 0.45f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress)
                                .fillMaxHeight()
                                .background(ElectricCrimson),
                        )
                    }
                }
            }
        }

        if (!isWide) {
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(ElectricCrimson.copy(alpha = 0.16f))
                    .border(1.dp, ElectricCrimson.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                    .clickable(onClick = onOpenEpg)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
            ) {
                Text(
                    text = "EPG",
                    color = ElectricCrimson,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
            }
            IconButton(
                onClick = onToggleFavorite,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    contentDescription = "Favorite",
                    tint = if (isFavorite) IptvGoldStar else TextMuted,
                    modifier = Modifier.size(20.dp),
                )
            }
        } else if (isFavorite) {
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Rounded.Star,
                contentDescription = "Favorite",
                tint = IptvGoldStar,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
fun IptvGuideRow(
    item: NumberedChannel,
    epg: EpgNowNext?,
    onFocused: () -> Unit,
    onPlay: () -> Unit,
    onOpenEpg: () -> Unit,
) {
    val ch = item.channel
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    LaunchedEffect(isFocused) {
        if (isFocused) onFocused()
    }
    val shape = RoundedCornerShape(10.dp)
    val progress = remember(epg) {
        if (epg != null) IptvViewModel.calcProgressFraction(epg.startEpochMs, epg.endEpochMs) else 0.35f
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("guide_row_${item.number}")
            .clip(shape)
            .background(if (isFocused) IptvRowFocused else IptvRowBg, shape)
            .border(if (isFocused) 2.dp else 1.dp, if (isFocused) ElectricCrimson else ObsidianOutline.copy(alpha = 0.4f), shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onOpenEpg,
            )
            .padding(9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .width(78.dp)
                .clickable(onClick = onPlay)
                .padding(end = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            IptvChannelLogo(logoUrl = ch.logo, channelName = ch.name, size = 40.dp)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = ch.name,
                color = TextPrimary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Box(
            modifier = Modifier
                .width(1.dp)
                .height(62.dp)
                .background(ObsidianOutline.copy(alpha = 0.45f)),
        )

        Spacer(modifier = Modifier.width(10.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "● ON AIR",
                    color = ElectricCrimson,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
                Text(
                    text = if (epg != null && epg.startLabel.isNotBlank()) "${epg.startLabel} – ${epg.endLabel}" else ch.cat,
                    color = TextSecondary,
                    fontSize = 10.sp,
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = epg?.title?.takeIf { it.isNotBlank() } ?: "Live IPTV Broadcast — Tap for Schedule",
                color = TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(5.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(ObsidianOutline.copy(alpha = 0.45f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .background(ElectricCrimson),
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(ObsidianBg.copy(alpha = 0.7f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val nextLabel = if (epg != null && epg.nextTitle.isNotBlank()) {
                    "Up Next${if (epg.nextStartLabel.isNotBlank()) " (${epg.nextStartLabel})" else ""}: ${epg.nextTitle}"
                } else {
                    "Open 3-day EPG schedule"
                }
                Text(
                    text = nextLabel,
                    color = TextSecondary,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 6.dp),
                )
                Text(
                    text = "Schedule ›",
                    color = ElectricCrimson,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
            }
        }
    }
}

@Composable
fun IptvInspectorPane(
    item: NumberedChannel?,
    epg: EpgNowNext?,
    isFavorite: Boolean,
    dayOffset: Int,
    programs: List<EpgProgram>,
    isLoading: Boolean,
    onPlay: (Channel) -> Unit,
    onToggleFavorite: (Channel) -> Unit,
    onSelectDayOffset: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .background(ObsidianSurface),
    ) {
        // Preview Header Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(172.dp)
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF13223D), Color(0xFF080E1A))
                    )
                ),
        ) {
            if (epg != null && epg.posterUrl.isNotBlank()) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(epg.posterUrl)
                        .crossfade(false)
                        .build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alpha = 0.42f,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0x33070B14), Color(0xF2070B14))
                        )
                    ),
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp),
                verticalArrangement = Arrangement.Bottom,
            ) {
                if (item != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IptvChannelLogo(logoUrl = item.channel.logo, channelName = item.channel.name, size = 36.dp)
                        Spacer(modifier = Modifier.width(9.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${IptvViewModel.padChannelNumber(item.number)} • ${item.channel.name}",
                                color = TextPrimary,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = item.channel.cat +
                                    IptvViewModel.formatLangLabel(item.channel.language).let { if (it.isNotEmpty()) " • $it" else "" },
                                color = TextSecondary,
                                fontSize = 10.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = epg?.title?.takeIf { it.isNotBlank() } ?: "Live IPTV Broadcast",
                        color = ElectricCrimson,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (epg != null && epg.startLabel.isNotBlank()) {
                            "${epg.startLabel} – ${epg.endLabel}" +
                                if (epg.nextTitle.isNotBlank()) " • Next: ${epg.nextTitle}" else ""
                        } else {
                            "Press OK to watch live"
                        },
                        color = TextSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IptvActionPillButton(
                            text = "▶ Watch Live",
                            isPrimary = true,
                            onClick = { onPlay(item.channel) },
                            modifier = Modifier.weight(1f),
                            testTag = "inspector_watch_btn",
                        )
                        IptvActionPillButton(
                            text = if (isFavorite) "★ Saved" else "☆ Save",
                            isPrimary = false,
                            textColor = if (isFavorite) IptvGoldStar else TextPrimary,
                            onClick = { onToggleFavorite(item.channel) },
                            testTag = "inspector_fav_btn",
                        )
                    }
                } else {
                    Text(
                        text = "Select a Channel",
                        color = TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                    Text(
                        text = "Highlight any channel to view its 3-day EPG schedule.",
                        color = TextSecondary,
                        fontSize = 12.sp,
                    )
                }
            }
        }

        HorizontalDivider(color = ObsidianOutline.copy(alpha = 0.45f))

        // Day Offset Tabs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF0B1220))
                .padding(horizontal = 8.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf(-1 to "Yesterday", 0 to "Today", 1 to "Tomorrow").forEach { (off, label) ->
                IptvDayTabButton(
                    label = label,
                    isActive = dayOffset == off,
                    onClick = { onSelectDayOffset(off) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        HorizontalDivider(color = ObsidianOutline.copy(alpha = 0.45f))

        // Schedule List
        EpgScheduleList(
            programs = programs,
            dayOffset = dayOffset,
            isLoading = isLoading,
            channelName = item?.channel?.name.orEmpty(),
            onPlayLive = { item?.let { onPlay(it.channel) } },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
fun IptvEpgModalDialog(
    item: NumberedChannel,
    dayOffset: Int,
    programs: List<EpgProgram>,
    isLoading: Boolean,
    onSelectDayOffset: (Int) -> Unit,
    onPlay: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(min = 320.dp, max = 560.dp)
                .testTag("epg_modal_dialog"),
            shape = RoundedCornerShape(16.dp),
            color = ObsidianSurface,
            border = BorderStroke(1.dp, ElectricCrimson.copy(alpha = 0.45f)),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        IptvChannelLogo(logoUrl = item.channel.logo, channelName = item.channel.name, size = 38.dp)
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${IptvViewModel.padChannelNumber(item.number)} • ${item.channel.name}",
                                color = TextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = item.channel.cat,
                                color = TextSecondary,
                                fontSize = 11.sp,
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IptvActionPillButton(
                            text = "▶ Watch",
                            isPrimary = true,
                            onClick = onPlay,
                            testTag = "epg_modal_watch_btn",
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        IconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close EPG",
                                tint = TextPrimary,
                            )
                        }
                    }
                }

                HorizontalDivider(color = ObsidianOutline.copy(alpha = 0.45f))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0B1220))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(-1 to "Yesterday", 0 to "Today", 1 to "Tomorrow").forEach { (off, label) ->
                        IptvDayTabButton(
                            label = label,
                            isActive = dayOffset == off,
                            onClick = { onSelectDayOffset(off) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                EpgScheduleList(
                    programs = programs,
                    dayOffset = dayOffset,
                    isLoading = isLoading,
                    channelName = item.channel.name,
                    onPlayLive = onPlay,
                    onRetry = onRetry,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun EpgScheduleList(
    programs: List<EpgProgram>,
    dayOffset: Int,
    isLoading: Boolean,
    channelName: String,
    onPlayLive: () -> Unit,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (isLoading) {
        Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(
                    color = ElectricCrimson,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Loading EPG…",
                    color = TextSecondary,
                    fontSize = 12.sp,
                )
            }
        }
        return
    }

    if (programs.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = if (channelName.isNotBlank()) "No schedule entries for $channelName" else "Select a channel for EPG",
                    color = TextSecondary,
                    fontSize = 12.sp,
                )
                if (onRetry != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    IptvActionPillButton(
                        text = "Retry EPG",
                        isPrimary = false,
                        onClick = onRetry,
                    )
                }
            }
        }
        return
    }

    val now = System.currentTimeMillis()
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        items(programs, key = { "${it.channelId}_${it.startEpochMs}_${it.title}" }) { prog ->
            val isLive = dayOffset == 0 && prog.startEpochMs > 0L && prog.endEpochMs > prog.startEpochMs &&
                now in prog.startEpochMs until prog.endEpochMs
            val cardShape = RoundedCornerShape(9.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(if (isLive) ElectricCrimson.copy(alpha = 0.14f) else IptvRowBg, cardShape)
                    .border(
                        width = 1.dp,
                        color = if (isLive) ElectricCrimson else ObsidianOutline.copy(alpha = 0.4f),
                        shape = cardShape,
                    )
                    .let { mod -> if (isLive) mod.clickable(onClick = onPlayLive) else mod }
                    .padding(9.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isLive) {
                        SmallPillTag(
                            text = "ON AIR",
                            bg = IptvLiveRed,
                            border = IptvLiveRed,
                            fg = Color.White,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(
                        text = "${EpgProgram.formatClockTime(prog.startEpochMs)} – ${EpgProgram.formatClockTime(prog.endEpochMs)}",
                        color = TextSecondary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (prog.category.isNotBlank()) {
                        Text(
                            text = " • ${prog.category}",
                            color = TextMuted,
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = prog.title,
                    color = TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (prog.description.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = prog.description,
                        color = TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (isLive) {
                    Spacer(modifier = Modifier.height(6.dp))
                    val pct = IptvViewModel.calcProgressFraction(prog.startEpochMs, prog.endEpochMs)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(ObsidianOutline.copy(alpha = 0.5f)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(pct)
                                .fillMaxHeight()
                                .background(ElectricCrimson),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun IptvActionPillButton(
    text: String,
    isPrimary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    textColor: Color = TextPrimary,
    testTag: String = "",
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val shape = RoundedCornerShape(8.dp)
    val bgBrush = if (isPrimary) {
        Brush.horizontalGradient(listOf(BroadcastCyan, Color(0xFF0284C7)))
    } else {
        Brush.horizontalGradient(listOf(ObsidianSurfaceBright, ObsidianSurfaceBright))
    }
    Box(
        modifier = modifier
            .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier)
            .height(34.dp)
            .clip(shape)
            .background(bgBrush, shape)
            .border(
                width = if (isFocused) 2.dp else 1.dp,
                color = if (isFocused) ElectricCrimson else if (isPrimary) Color.Transparent else ObsidianOutline,
                shape = shape,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (isPrimary) Color.White else textColor,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
        )
    }
}

@Composable
fun IptvDayTabButton(
    label: String,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier = modifier
            .height(30.dp)
            .clip(shape)
            .background(if (isActive) BroadcastCyan else IptvRowBg, shape)
            .border(
                width = if (isFocused) 2.dp else 1.dp,
                color = if (isFocused || isActive) ElectricCrimson else ObsidianOutline.copy(alpha = 0.5f),
                shape = shape,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (isActive || isFocused) Color.White else TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
fun SmallPillTag(
    text: String,
    bg: Color,
    border: Color,
    fg: Color,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 8.5.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = 0.4.sp,
        )
    }
}

@Composable
fun IptvAppUpdateDialog(
    info: AppUpdateInfo,
    onUpdateNow: () -> Unit,
    onViewReleaseNotes: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sizeText = AppUpdateInfo.formatSize(info.apkSizeBytes)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("app_update_dialog"),
        containerColor = ObsidianSurface,
        titleContentColor = TextPrimary,
        textContentColor = TextSecondary,
        icon = {
            Icon(
                imageVector = Icons.Rounded.SystemUpdate,
                contentDescription = stringResource(R.string.update_dialog_title),
                tint = ElectricCrimson,
                modifier = Modifier.size(32.dp),
            )
        },
        title = {
            Text(
                text = stringResource(R.string.update_dialog_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = ObsidianSurfaceHigh,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(
                                R.string.update_version_transition,
                                info.currentVersionName,
                                info.latestVersionName,
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold,
                        )
                        if (sizeText.isNotEmpty()) {
                            Text(
                                text = sizeText,
                                style = MaterialTheme.typography.labelMedium,
                                color = ElectricCrimson,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                if (info.releaseNotes.isNotBlank()) {
                    Text(
                        text = info.releaseNotes,
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
                    )
                }
                Text(
                    text = stringResource(R.string.update_install_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onUpdateNow,
                modifier = Modifier.testTag("update_now_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BroadcastCyan,
                    contentColor = Color.White,
                ),
            ) {
                Text(
                    text = stringResource(R.string.update_now),
                    fontWeight = FontWeight.Bold,
                )
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    onClick = onViewReleaseNotes,
                    modifier = Modifier.testTag("update_notes_button"),
                ) {
                    Text(stringResource(R.string.update_release_page), color = ElectricCrimson)
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("update_later_button"),
                ) {
                    Text(stringResource(R.string.update_later), color = TextSecondary)
                }
            }
        },
    )
}
