package com.example.iptv

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.rounded.CalendarMonth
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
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
import com.example.R
import com.example.stream.EpgNowNext
import com.example.stream.EpgProgram
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.VistaarAccent
import com.example.ui.theme.VistaarAccentDark
import com.example.ui.theme.VistaarBg
import com.example.ui.theme.VistaarDim
import com.example.ui.theme.VistaarFill
import com.example.ui.theme.VistaarHair
import com.example.ui.theme.VistaarInk
import com.example.ui.theme.VistaarInk2
import com.example.ui.theme.VistaarLive
import com.example.ui.theme.VistaarMuted
import com.example.ui.theme.VistaarSel
import com.example.ui.theme.VistaarStar
import com.example.ui.theme.VistaarSurface
import com.example.ui.theme.VistaarSurface2
import com.example.ui.theme.VistaarText
import com.example.update.AppUpdateInfo
import java.util.Locale

@Composable
fun IptvChannelLogo(
    logoUrl: String,
    channelName: String,
    size: Dp,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 10.dp,
    onLight: Boolean = false,
) {
    val initials = remember(channelName) {
        channelName.trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .take(2)
            .joinToString("") { it.first().uppercaseChar().toString() }
            .ifBlank { "TV" }
    }
    val boxBg = if (onLight) VistaarInk.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.08f)
    val boxBorder = if (onLight) VistaarInk.copy(alpha = 0.12f) else VistaarHair

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(cornerRadius))
            .background(boxBg)
            .border(1.dp, boxBorder, RoundedCornerShape(cornerRadius)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = initials,
            color = if (onLight) VistaarAccentDark else VistaarAccent,
            fontSize = (size.value * 0.31f).sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        if (logoUrl.isNotBlank()) {
            AsyncImage(
                model = logoUrl,
                contentDescription = channelName,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(3.dp),
            )
        }
    }
}

@Composable
fun IptvGroupSidebar(
    liveByGenre: Boolean,
    groups: List<GroupCount>,
    languages: List<GroupCount>,
    totalCount: Int,
    favCount: Int,
    selectedCategory: String,
    selectedLanguage: String,
    activeTab: IptvTab,
    onToggleMode: (Boolean) -> Unit,
    onSelectCategory: (String) -> Unit,
    onSelectLanguage: (String) -> Unit,
    onSelectFavorites: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 12.dp),
    ) {
        VistaarSegmentedToggle(
            leftLabel = "Genre",
            rightLabel = "Language",
            leftSelected = liveByGenre,
            onSelectLeft = { onToggleMode(true) },
            onSelectRight = { onToggleMode(false) },
        )
        Spacer(modifier = Modifier.height(10.dp))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (liveByGenre) {
                item(key = "grp_all") {
                    VistaarCategoryRow(
                        label = "All Channels",
                        count = totalCount,
                        isActive = activeTab == IptvTab.CHANNELS && selectedCategory == "All",
                        onClick = { onSelectCategory("All") },
                    )
                }
                item(key = "grp_fav") {
                    VistaarCategoryRow(
                        label = "Favourites",
                        count = favCount,
                        isActive = activeTab == IptvTab.FAVORITES,
                        onClick = onSelectFavorites,
                    )
                }
                items(groups, key = { "grp_${it.name}" }) { group ->
                    VistaarCategoryRow(
                        label = group.name,
                        count = group.count,
                        isActive = activeTab == IptvTab.CHANNELS && selectedCategory == group.name,
                        onClick = { onSelectCategory(group.name) },
                    )
                }
            } else {
                item(key = "lang_all") {
                    VistaarCategoryRow(
                        label = "All Languages",
                        count = totalCount,
                        isActive = selectedLanguage == "All",
                        onClick = { onSelectLanguage("All") },
                    )
                }
                items(languages, key = { "lang_${it.name}" }) { lang ->
                    VistaarCategoryRow(
                        label = lang.name,
                        count = lang.count,
                        isActive = selectedLanguage == lang.name,
                        onClick = { onSelectLanguage(lang.name) },
                    )
                }
            }
        }
    }
}

@Composable
private fun VistaarCategoryRow(
    label: String,
    count: Int,
    isActive: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.02f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "cat_scale",
    )

    val bgColor = when {
        isFocused -> VistaarText
        isActive -> VistaarSel
        else -> Color.Transparent
    }
    val fgColor = when {
        isFocused -> VistaarInk
        isActive -> VistaarText
        else -> VistaarMuted
    }
    val countColor = when {
        isFocused -> VistaarInk2
        isActive -> VistaarAccent
        else -> VistaarDim
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .scale(scale)
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor, RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            color = fgColor,
            fontSize = 13.sp,
            fontWeight = if (isActive || isFocused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = count.toString(),
            color = countColor,
            fontSize = 11.5.sp,
            fontFamily = JetBrainsMonoFontFamily,
            fontWeight = FontWeight.Medium,
        )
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
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenEpg: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ch = item.channel
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.015f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "ch_row_scale",
    )

    LaunchedEffect(isFocused) {
        if (isFocused) onFocused()
    }

    val shape = RoundedCornerShape(16.dp)
    val bgColor = when {
        isFocused -> VistaarText
        isSelected && isWide -> VistaarSel
        else -> Color.White.copy(alpha = 0.03f)
    }
    val primaryInk = if (isFocused) VistaarInk else VistaarText
    val secondaryInk = if (isFocused) VistaarInk2 else VistaarMuted
    val accentInk = if (isFocused) VistaarAccentDark else VistaarAccent
    val dimInk = if (isFocused) VistaarInk2.copy(alpha = 0.78f) else VistaarDim

    Row(
        modifier = modifier
            .fillMaxWidth()
            .scale(scale)
            .clip(shape)
            .background(bgColor, shape)
            .border(
                width = if (isFocused) 0.dp else 1.dp,
                color = if (isSelected && isWide) Color.White.copy(alpha = 0.16f) else VistaarHair,
                shape = shape,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("channel_row_${item.number}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = IptvViewModel.padChannelNumber(item.number),
            color = if (isFocused || (isSelected && isWide)) accentInk else dimInk,
            fontSize = 11.5.sp,
            fontFamily = JetBrainsMonoFontFamily,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(34.dp),
        )
        IptvChannelLogo(
            logoUrl = ch.logo,
            channelName = ch.name,
            size = if (isWide) 42.dp else 44.dp,
            cornerRadius = 10.dp,
            onLight = isFocused,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = ch.name,
                    color = primaryInk,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (IptvViewModel.isHdChannel(ch)) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (isFocused) VistaarInk.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.12f))
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = "HD",
                            color = primaryInk,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.5.sp,
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = epg?.title?.ifBlank { ch.cat.ifBlank { "Live broadcast" } }
                    ?: ch.cat.ifBlank { "Live broadcast" },
                color = secondaryInk,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (epg != null && epg.startEpochMs > 0L && epg.endEpochMs > epg.startEpochMs) {
                Spacer(modifier = Modifier.height(5.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VistaarProgressBar(
                        progress = IptvViewModel.calcProgressFraction(epg.startEpochMs, epg.endEpochMs),
                        onLight = isFocused,
                        height = 2.5.dp,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = EpgProgram.formatClockTime(epg.endEpochMs),
                        color = dimInk,
                        fontSize = 10.sp,
                        fontFamily = JetBrainsMonoFontFamily,
                        maxLines = 1,
                    )
                }
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        if (!isWide) {
            IconButton(
                onClick = onOpenEpg,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.CalendarMonth,
                    contentDescription = "Schedule",
                    tint = if (isFocused) VistaarInk2 else VistaarMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        IconButton(
            onClick = onToggleFavorite,
            modifier = Modifier.size(38.dp),
        ) {
            Icon(
                imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                contentDescription = if (isFavorite) "Remove favorite" else "Add favorite",
                tint = when {
                    isFavorite && isFocused -> VistaarAccentDark
                    isFavorite -> VistaarStar
                    isFocused -> VistaarInk2
                    else -> VistaarDim
                },
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
fun IptvGuideRow(
    item: NumberedChannel,
    epg: EpgNowNext?,
    isFavorite: Boolean,
    isWide: Boolean,
    onPlay: () -> Unit,
    onOpenEpg: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    val ch = item.channel
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.012f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "guide_row_scale",
    )
    val shape = RoundedCornerShape(16.dp)
    val bgColor = if (isFocused) VistaarText else VistaarSurface.copy(alpha = 0.72f)
    val primaryInk = if (isFocused) VistaarInk else VistaarText
    val secondaryInk = if (isFocused) VistaarInk2 else VistaarMuted
    val accentInk = if (isFocused) VistaarAccentDark else VistaarAccent

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .scale(scale)
            .clip(shape)
            .background(bgColor, shape)
            .border(1.dp, if (isFocused) Color.Transparent else VistaarHair, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onOpenEpg,
            )
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("guide_row_${item.number}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IptvChannelLogo(
            logoUrl = ch.logo,
            channelName = ch.name,
            size = 44.dp,
            cornerRadius = 11.dp,
            onLight = isFocused,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = ch.name,
                    color = primaryInk,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (epg != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "${EpgProgram.formatClockTime(epg.startEpochMs)} – ${EpgProgram.formatClockTime(epg.endEpochMs)}",
                        color = accentInk,
                        fontSize = 11.sp,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = epg?.title?.ifBlank { "Tap for 3-day schedule" } ?: "Tap for 3-day schedule",
                color = if (epg != null) primaryInk.copy(alpha = 0.90f) else secondaryInk,
                fontSize = 13.sp,
                fontWeight = if (epg != null) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (epg != null && epg.startEpochMs > 0L && epg.endEpochMs > epg.startEpochMs) {
                Spacer(modifier = Modifier.height(6.dp))
                VistaarProgressBar(
                    progress = IptvViewModel.calcProgressFraction(epg.startEpochMs, epg.endEpochMs),
                    onLight = isFocused,
                    height = 2.5.dp,
                )
            }
            if (epg != null && epg.nextTitle.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Up next · ${epg.nextTitle}",
                    color = secondaryInk,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        if (isWide) {
            VistaarPillButton(
                text = "Watch",
                icon = Icons.Rounded.PlayArrow,
                isPrimary = !isFocused,
                onClick = onPlay,
                height = 36.dp,
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        IconButton(onClick = onToggleFavorite, modifier = Modifier.size(38.dp)) {
            Icon(
                imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                contentDescription = "Toggle favorite",
                tint = when {
                    isFavorite && isFocused -> VistaarAccentDark
                    isFavorite -> VistaarStar
                    isFocused -> VistaarInk2
                    else -> VistaarDim
                },
                modifier = Modifier.size(18.dp),
            )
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
    onPlay: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenFullSchedule: () -> Unit,
    onSelectDayOffset: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .padding(start = 16.dp, end = 22.dp, top = 8.dp, bottom = 14.dp),
    ) {
        if (item == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "Select a channel to preview",
                    color = VistaarMuted,
                    fontSize = 14.sp,
                )
            }
            return@Column
        }

        val ch = item.channel
        val liveProgram = remember(programs, dayOffset) {
            val now = System.currentTimeMillis()
            programs.firstOrNull {
                dayOffset == 0 && it.startEpochMs > 0L && now in it.startEpochMs until it.endEpochMs
            } ?: programs.firstOrNull()
        }

        // Vistaar 24.dp rounded 16:9 preview card with ArtScene/poster + LIVE badge + logo
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(22.dp))
                .background(VistaarSurface)
                .border(1.dp, VistaarHair, RoundedCornerShape(22.dp)),
        ) {
            VistaarArtScene(
                seed = "${ch.id}_${ch.name}_${ch.cat}",
                modifier = Modifier.fillMaxSize(),
            )
            if (epg?.posterUrl?.isNotBlank() == true) {
                AsyncImage(
                    model = epg.posterUrl,
                    contentDescription = epg.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Black.copy(alpha = 0.14f),
                                0.48f to Color.Transparent,
                                1.0f to Color(0xE607080A),
                            )
                        )
                    )
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VistaarLiveBadge()
                Text(
                    text = "CH ${IptvViewModel.padChannelNumber(item.number)}",
                    color = VistaarText.copy(alpha = 0.9f),
                    fontSize = 11.sp,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.46f))
                        .padding(horizontal = 9.dp, vertical = 3.dp),
                )
            }
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IptvChannelLogo(
                        logoUrl = ch.logo,
                        channelName = ch.name,
                        size = 42.dp,
                        cornerRadius = 11.dp,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = ch.name,
                            color = VistaarText,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = ch.cat.ifBlank { "Live TV" },
                            color = VistaarText.copy(alpha = 0.78f),
                            fontSize = 11.5.sp,
                            maxLines = 1,
                        )
                    }
                }
                if (ch.language.isNotBlank()) {
                    Text(
                        text = IptvViewModel.formatLangLabel(ch.language).uppercase(Locale.US),
                        color = VistaarText.copy(alpha = 0.85f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.6.sp,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Show title & time progress
        Text(
            text = epg?.title?.ifBlank { liveProgram?.title ?: ch.name }
                ?: liveProgram?.title
                ?: ch.name,
            color = VistaarText,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.3).sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        if (epg != null && epg.startEpochMs > 0L && epg.endEpochMs > epg.startEpochMs) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${EpgProgram.formatClockTime(epg.startEpochMs)} – ${EpgProgram.formatClockTime(epg.endEpochMs)}",
                    color = VistaarAccent,
                    fontSize = 12.sp,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Medium,
                )
                if (epg.nextTitle.isNotBlank()) {
                    Text(
                        text = "Next: ${epg.nextTitle}",
                        color = VistaarMuted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            VistaarProgressBar(
                progress = IptvViewModel.calcProgressFraction(epg.startEpochMs, epg.endEpochMs),
                height = 3.5.dp,
            )
        }

        val desc = liveProgram?.description?.takeIf { it.isNotBlank() }
        if (desc != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = desc,
                color = VistaarMuted,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Action pills row (Watch, Schedule, Favorite)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VistaarPillButton(
                text = "Watch Live",
                icon = Icons.Rounded.PlayArrow,
                isPrimary = true,
                onClick = onPlay,
                height = 40.dp,
                testTag = "inspector_watch_btn",
            )
            VistaarPillButton(
                text = "Schedule",
                icon = Icons.Rounded.CalendarMonth,
                onClick = onOpenFullSchedule,
                height = 40.dp,
                testTag = "inspector_epg_btn",
            )
            VistaarCircleIconButton(
                icon = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                contentDescription = if (isFavorite) "Remove favorite" else "Add favorite",
                iconTint = if (isFavorite) VistaarStar else VistaarText,
                onClick = onToggleFavorite,
                size = 40.dp,
                testTag = "inspector_fav_btn",
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Compact 3-day schedule header inside inspector
        Row(
            modifier = Modifier.fillMaxWidth(),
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
        Spacer(modifier = Modifier.height(8.dp))

        EpgScheduleList(
            programs = programs,
            dayOffset = dayOffset,
            isLoading = isLoading,
            channelName = ch.name,
            onPlayLive = onPlay,
            modifier = Modifier.weight(1f),
        )

        Spacer(modifier = Modifier.height(6.dp))
        VistaarKeyHintRow(
            hints = listOf("OK to watch", "★ favourite", "◀ categories"),
            modifier = Modifier.fillMaxWidth(),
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
                .fillMaxWidth(0.92f)
                .heightIn(min = 340.dp, max = 580.dp)
                .testTag("epg_modal_dialog"),
            shape = RoundedCornerShape(24.dp),
            color = VistaarSurface,
            border = BorderStroke(1.dp, VistaarHair),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        IptvChannelLogo(
                            logoUrl = item.channel.logo,
                            channelName = item.channel.name,
                            size = 42.dp,
                            cornerRadius = 11.dp,
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.channel.name,
                                color = VistaarText,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "CH ${IptvViewModel.padChannelNumber(item.number)} · ${item.channel.cat.ifBlank { "Live TV" }}",
                                color = VistaarMuted,
                                fontSize = 11.5.sp,
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VistaarPillButton(
                            text = "Watch",
                            icon = Icons.Rounded.PlayArrow,
                            isPrimary = true,
                            onClick = onPlay,
                            height = 36.dp,
                            testTag = "epg_modal_watch_btn",
                        )
                        VistaarCircleIconButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "Close EPG",
                            onClick = onDismiss,
                            size = 36.dp,
                        )
                    }
                }

                HorizontalDivider(color = VistaarHair)

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(VistaarSurface2)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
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
                    color = VistaarAccent,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(26.dp),
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Loading schedule…",
                    color = VistaarMuted,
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
                .padding(18.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = if (channelName.isNotBlank()) "No schedule entries for $channelName" else "Select a channel for guide",
                    color = VistaarMuted,
                    fontSize = 12.sp,
                )
                if (onRetry != null) {
                    Spacer(modifier = Modifier.height(10.dp))
                    VistaarPillButton(
                        text = "Retry EPG",
                        onClick = onRetry,
                        height = 36.dp,
                    )
                }
            }
        }
        return
    }

    val now = System.currentTimeMillis()
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(vertical = 4.dp, horizontal = 2.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(programs, key = { "${it.channelId}_${it.startEpochMs}_${it.title}" }) { prog ->
            val isLive = dayOffset == 0 && prog.startEpochMs > 0L && prog.endEpochMs > prog.startEpochMs &&
                now in prog.startEpochMs until prog.endEpochMs
            val cardShape = RoundedCornerShape(12.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(if (isLive) VistaarSel else Color.White.copy(alpha = 0.03f), cardShape)
                    .border(
                        width = 1.dp,
                        color = if (isLive) VistaarAccent.copy(alpha = 0.55f) else VistaarHair,
                        shape = cardShape,
                    )
                    .let { mod -> if (isLive) mod.clickable(onClick = onPlayLive) else mod }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isLive) {
                        VistaarLiveBadge(text = "NOW")
                        Spacer(modifier = Modifier.width(7.dp))
                    }
                    Text(
                        text = "${EpgProgram.formatClockTime(prog.startEpochMs)} – ${EpgProgram.formatClockTime(prog.endEpochMs)}",
                        color = if (isLive) VistaarAccent else VistaarMuted,
                        fontSize = 11.sp,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Medium,
                    )
                    if (prog.category.isNotBlank()) {
                        Text(
                            text = " · ${prog.category}",
                            color = VistaarDim,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = prog.title,
                    color = VistaarText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isLive) {
                    Spacer(modifier = Modifier.height(6.dp))
                    VistaarProgressBar(
                        progress = IptvViewModel.calcProgressFraction(prog.startEpochMs, prog.endEpochMs),
                        height = 2.5.dp,
                    )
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
    textColor: Color = VistaarText,
    testTag: String = "",
) {
    VistaarPillButton(
        text = text,
        onClick = onClick,
        modifier = modifier,
        isPrimary = isPrimary,
        textColor = textColor,
        height = 36.dp,
        testTag = testTag,
    )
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
    val bg = when {
        isFocused -> VistaarText
        isActive -> VistaarSel
        else -> Color.White.copy(alpha = 0.04f)
    }
    val fg = when {
        isFocused -> VistaarInk
        isActive -> VistaarText
        else -> VistaarMuted
    }
    Box(
        modifier = modifier
            .height(32.dp)
            .clip(CircleShape)
            .background(bg, CircleShape)
            .border(1.dp, if (isFocused) Color.Transparent else VistaarHair, CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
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
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, border, CircleShape)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.5.sp,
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
        containerColor = VistaarSurface,
        titleContentColor = VistaarText,
        textContentColor = VistaarMuted,
        shape = RoundedCornerShape(24.dp),
        icon = {
            Icon(
                imageVector = Icons.Rounded.SystemUpdate,
                contentDescription = stringResource(R.string.update_dialog_title),
                tint = VistaarAccent,
                modifier = Modifier.size(30.dp),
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
                    shape = RoundedCornerShape(12.dp),
                    color = VistaarSurface2,
                    border = BorderStroke(1.dp, VistaarHair),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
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
                            color = VistaarText,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                        )
                        if (sizeText.isNotEmpty()) {
                            Text(
                                text = sizeText,
                                style = MaterialTheme.typography.labelMedium,
                                color = VistaarAccent,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                if (info.releaseNotes.isNotBlank()) {
                    Text(
                        text = info.releaseNotes,
                        style = MaterialTheme.typography.bodyMedium,
                        color = VistaarText,
                    )
                }
                Text(
                    text = stringResource(R.string.update_install_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = VistaarMuted,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onUpdateNow,
                shape = CircleShape,
                modifier = Modifier.testTag("update_now_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = VistaarText,
                    contentColor = VistaarInk,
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
                    Text(stringResource(R.string.update_release_page), color = VistaarAccent)
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("update_later_button"),
                ) {
                    Text(stringResource(R.string.update_later), color = VistaarMuted)
                }
            }
        },
    )
}
