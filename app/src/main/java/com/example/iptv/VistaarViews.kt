package com.example.iptv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.stream.Channel
import com.example.stream.EpgNowNext
import com.example.stream.EpgProgram
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.VistaarAccent
import com.example.ui.theme.VistaarBg
import com.example.ui.theme.VistaarDim
import com.example.ui.theme.VistaarHair
import com.example.ui.theme.VistaarMuted
import com.example.ui.theme.VistaarStar
import com.example.ui.theme.VistaarSurface
import com.example.ui.theme.VistaarText
import java.util.Locale

@Composable
fun VistaarHomeView(
    state: IptvUiState,
    isWide: Boolean,
    onPlayChannel: (Channel) -> Unit,
    onToggleFavorite: (Channel) -> Unit,
    onOpenEpg: (NumberedChannel) -> Unit,
    onBrowseCategory: (String) -> Unit,
    onGoLiveTv: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val searchActive = state.searchQuery.isNotBlank()
    val pool = if (searchActive) state.filteredChannels else state.allChannels

    val heroItem = remember(pool, state.epgSummary) {
        pool.firstOrNull { IptvViewModel.lookupEpg(it.channel, state.epgSummary) != null && it.channel.logo.isNotBlank() }
            ?: pool.firstOrNull { IptvViewModel.isHdChannel(it.channel) }
            ?: pool.firstOrNull()
    }

    val recentItems = remember(state.allChannels, state.recentKeys) {
        val byKey = state.allChannels.associateBy { it.channel.stableKey }
        state.recentKeys.mapNotNull { byKey[it] }.take(12)
    }

    val favItems = remember(state.allChannels, state.favoriteKeys) {
        state.allChannels.filter { state.favoriteKeys.contains(it.channel.stableKey) }.take(16)
    }

    val genreRails = remember(pool) {
        pool.groupBy { it.channel.cat.ifBlank { "Live TV" } }
            .entries
            .filter { it.value.size >= 3 }
            .sortedByDescending { it.value.size }
            .take(5)
            .map { it.key to it.value.take(14) }
    }

    val sidePad = if (isWide) 28.dp else 14.dp
    val cardWidth = if (isWide) 232.dp else 196.dp

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        // Hero Spotlight Banner (exact Vistaar calm cinematic style)
        if (heroItem != null && !searchActive) {
            item(key = "home_hero") {
                val epg = IptvViewModel.lookupEpg(heroItem.channel, state.epgSummary)
                VistaarHeroSpotlight(
                    item = heroItem,
                    epg = epg,
                    isFavorite = state.favoriteKeys.contains(heroItem.channel.stableKey),
                    isWide = isWide,
                    onWatch = { onPlayChannel(heroItem.channel) },
                    onSchedule = { onOpenEpg(heroItem) },
                    onToggleFavorite = { onToggleFavorite(heroItem.channel) },
                    modifier = Modifier.padding(horizontal = sidePad),
                )
            }
        }

        // If searching inside Home, show clean matching grid
        if (searchActive) {
            item(key = "search_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = sidePad),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Results for \"${state.searchQuery.trim()}\"",
                        color = VistaarText,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${pool.size} channels",
                        color = VistaarMuted,
                        fontSize = 12.sp,
                        fontFamily = JetBrainsMonoFontFamily,
                    )
                }
            }
            items(pool.chunked(if (isWide) 4 else 2), key = { row -> "sr_${row.first().channel.stableKey}" }) { row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = sidePad),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    row.forEach { item ->
                        VistaarArtworkCard(
                            item = item,
                            epg = IptvViewModel.lookupEpg(item.channel, state.epgSummary),
                            isFavorite = state.favoriteKeys.contains(item.channel.stableKey),
                            onClick = { onPlayChannel(item.channel) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat((if (isWide) 4 else 2) - row.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        } else {
            // Recently Watched rail
            if (recentItems.isNotEmpty()) {
                item(key = "rail_recents") {
                    VistaarRailSection(
                        title = "Continue Watching",
                        subtitle = "${recentItems.size}",
                        items = recentItems,
                        epgSummary = state.epgSummary,
                        favoriteKeys = state.favoriteKeys,
                        cardWidth = cardWidth,
                        sidePad = sidePad,
                        onPlayChannel = onPlayChannel,
                    )
                }
            }

            // Favourites rail
            if (favItems.isNotEmpty()) {
                item(key = "rail_favs") {
                    VistaarRailSection(
                        title = "Favourites",
                        subtitle = "${favItems.size}",
                        items = favItems,
                        epgSummary = state.epgSummary,
                        favoriteKeys = state.favoriteKeys,
                        cardWidth = cardWidth,
                        sidePad = sidePad,
                        onPlayChannel = onPlayChannel,
                    )
                }
            }

            // Genre horizontal rails
            items(genreRails, key = { "rail_${it.first}" }) { (genre, chList) ->
                VistaarRailSection(
                    title = genre,
                    subtitle = "See all",
                    items = chList,
                    epgSummary = state.epgSummary,
                    favoriteKeys = state.favoriteKeys,
                    cardWidth = cardWidth,
                    sidePad = sidePad,
                    onPlayChannel = onPlayChannel,
                    onHeaderAction = { onBrowseCategory(genre) },
                )
            }

            // Quick jump footer pill
            item(key = "browse_all_footer") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = sidePad, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    VistaarPillButton(
                        text = "Browse All ${state.allChannels.size} Live Channels",
                        onClick = onGoLiveTv,
                        height = 42.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun VistaarHeroSpotlight(
    item: NumberedChannel,
    epg: EpgNowNext?,
    isFavorite: Boolean,
    isWide: Boolean,
    onWatch: () -> Unit,
    onSchedule: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ch = item.channel
    val shape = RoundedCornerShape(if (isWide) 28.dp else 22.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(if (isWide) 268.dp else 226.dp)
            .clip(shape)
            .background(VistaarSurface)
            .border(1.dp, VistaarHair, shape),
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
        // Soft left-to-right scrim for Vistaar's clean hero typography readability
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        colorStops = arrayOf(
                            0.0f to Color(0xEC07080A),
                            0.55f to Color(0xBA07080A),
                            1.0f to Color(0x3007080A),
                        )
                    )
                )
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Transparent,
                            0.58f to Color.Transparent,
                            1.0f to Color(0xCC07080A),
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(if (isWide) 0.68f else 0.96f)
                .padding(horizontal = if (isWide) 28.dp else 18.dp, vertical = if (isWide) 24.dp else 18.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VistaarLiveBadge()
                Text(
                    text = ch.cat.ifBlank { "Live TV" }.uppercase(Locale.US),
                    color = VistaarText.copy(alpha = 0.78f),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                )
                if (ch.language.isNotBlank()) {
                    Text(
                        text = "· ${IptvViewModel.formatLangLabel(ch.language)}",
                        color = VistaarMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IptvChannelLogo(
                    logoUrl = ch.logo,
                    channelName = ch.name,
                    size = if (isWide) 48.dp else 40.dp,
                    cornerRadius = 12.dp,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = epg?.title?.ifBlank { ch.name } ?: ch.name,
                        color = VistaarText,
                        fontSize = if (isWide) 26.sp else 20.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (epg != null && epg.title.isNotBlank()) {
                            "${ch.name}  ·  ${EpgProgram.formatClockTime(epg.startEpochMs)} – ${EpgProgram.formatClockTime(epg.endEpochMs)}"
                        } else {
                            "CH ${IptvViewModel.padChannelNumber(item.number)}  ·  Streaming Live"
                        },
                        color = VistaarText.copy(alpha = 0.75f),
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (epg != null && epg.startEpochMs > 0L && epg.endEpochMs > epg.startEpochMs) {
                Spacer(modifier = Modifier.height(10.dp))
                VistaarProgressBar(
                    progress = IptvViewModel.calcProgressFraction(epg.startEpochMs, epg.endEpochMs),
                    height = 3.5.dp,
                    modifier = Modifier.fillMaxWidth(0.75f),
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                VistaarPillButton(
                    text = "Watch Live",
                    icon = Icons.Rounded.PlayArrow,
                    isPrimary = true,
                    onClick = onWatch,
                    height = 42.dp,
                    testTag = "hero_watch_btn",
                )
                VistaarPillButton(
                    text = "Schedule",
                    icon = Icons.Rounded.CalendarMonth,
                    onClick = onSchedule,
                    height = 42.dp,
                    testTag = "hero_schedule_btn",
                )
                VistaarCircleIconButton(
                    icon = if (isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    contentDescription = "Favorite",
                    iconTint = if (isFavorite) VistaarStar else VistaarText,
                    onClick = onToggleFavorite,
                    size = 42.dp,
                    testTag = "hero_fav_btn",
                )
            }
        }
    }
}

@Composable
private fun VistaarRailSection(
    title: String,
    subtitle: String,
    items: List<NumberedChannel>,
    epgSummary: Map<String, EpgNowNext>,
    favoriteKeys: Set<String>,
    cardWidth: androidx.compose.ui.unit.Dp,
    sidePad: androidx.compose.ui.unit.Dp,
    onPlayChannel: (Channel) -> Unit,
    onHeaderAction: (() -> Unit)? = null,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = sidePad),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = VistaarText,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.2).sp,
            )
            if (onHeaderAction != null) {
                VistaarPillButton(
                    text = subtitle,
                    onClick = onHeaderAction,
                    height = 30.dp,
                )
            } else {
                Text(
                    text = subtitle,
                    color = VistaarDim,
                    fontSize = 12.sp,
                    fontFamily = JetBrainsMonoFontFamily,
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        LazyRow(
            contentPadding = PaddingValues(horizontal = sidePad),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(items, key = { "${title}_${it.channel.stableKey}" }) { item ->
                VistaarArtworkCard(
                    item = item,
                    epg = IptvViewModel.lookupEpg(item.channel, epgSummary),
                    isFavorite = favoriteKeys.contains(item.channel.stableKey),
                    onClick = { onPlayChannel(item.channel) },
                    modifier = Modifier.width(cardWidth),
                )
            }
        }
    }
}

@Composable
fun VistaarHdView(
    state: IptvUiState,
    isWide: Boolean,
    onPlayChannel: (Channel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hdChannels = state.filteredChannels
    val sidePad = if (isWide) 28.dp else 14.dp
    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = sidePad, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Hd,
                    contentDescription = null,
                    tint = VistaarAccent,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = "HD & Full HD Channels",
                    color = VistaarText,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = "${hdChannels.size} channels",
                color = VistaarMuted,
                fontSize = 12.sp,
                fontFamily = JetBrainsMonoFontFamily,
            )
        }
        if (hdChannels.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "No HD channels matched your filter",
                    color = VistaarMuted,
                    fontSize = 14.sp,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = if (isWide) 216.dp else 160.dp),
                contentPadding = PaddingValues(horizontal = sidePad, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(hdChannels, key = { "hd_${it.channel.stableKey}" }) { item ->
                    VistaarArtworkCard(
                        item = item,
                        epg = IptvViewModel.lookupEpg(item.channel, state.epgSummary),
                        isFavorite = state.favoriteKeys.contains(item.channel.stableKey),
                        onClick = { onPlayChannel(item.channel) },
                    )
                }
            }
        }
    }
}

@Composable
fun VistaarFavoritesView(
    state: IptvUiState,
    isWide: Boolean,
    onPlayChannel: (Channel) -> Unit,
    onGoLiveTv: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val favs = state.filteredChannels
    val sidePad = if (isWide) 28.dp else 14.dp
    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = sidePad, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (state.activeTab == IptvTab.RECENTS) "Recently Watched" else "Favourites",
                color = VistaarText,
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "${favs.size} channels",
                color = VistaarMuted,
                fontSize = 12.sp,
                fontFamily = JetBrainsMonoFontFamily,
            )
        }
        if (favs.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Rounded.StarBorder,
                        contentDescription = null,
                        tint = VistaarDim,
                        modifier = Modifier.size(44.dp),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "No favourite channels yet",
                        color = VistaarText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Star any channel in Live TV to keep it here",
                        color = VistaarMuted,
                        fontSize = 12.5.sp,
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    VistaarPillButton(
                        text = "Browse Live TV",
                        isPrimary = true,
                        onClick = onGoLiveTv,
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = if (isWide) 186.dp else 146.dp),
                contentPadding = PaddingValues(horizontal = sidePad, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(favs, key = { "fav_${it.channel.stableKey}" }) { item ->
                    VistaarBigLogoCard(
                        item = item,
                        epg = IptvViewModel.lookupEpg(item.channel, state.epgSummary),
                        onClick = { onPlayChannel(item.channel) },
                    )
                }
            }
        }
    }
}
