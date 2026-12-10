package com.example.iptv

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.stream.Channel
import com.example.ui.theme.BroadcastCyan
import com.example.ui.theme.ElectricCrimson
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.ObsidianOutline
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianSurfaceBright
import com.example.ui.theme.ObsidianSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val IptvHeaderBg = Color(0xFF0B111E)
private val IptvLiveRed = Color(0xFFFF3B4E)

@Composable
fun IptvPortalScreen(
    state: IptvUiState,
    isServerRunning: Boolean,
    onPlayChannel: (Channel) -> Unit,
    onOpenServer: () -> Unit,
    onSelectTab: (IptvTab) -> Unit,
    onSelectCategory: (String) -> Unit,
    onSelectLanguage: (String) -> Unit,
    onToggleLangStrip: () -> Unit,
    onToggleSearch: (Boolean) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onToggleFavorite: (Channel) -> Unit,
    onFocusChannel: (NumberedChannel) -> Unit,
    onSelectInspectorDayOffset: (Int) -> Unit,
    onOpenEpgModal: (NumberedChannel) -> Unit,
    onSelectModalDayOffset: (Int) -> Unit,
    onCloseEpgModal: () -> Unit,
    onRetryModalEpg: () -> Unit,
    onResetFilters: () -> Unit,
    onRefresh: () -> Unit,
    onCheckUpdate: () -> Unit,
    onDownloadUpdate: (String) -> Unit,
    onDismissUpdateBanner: () -> Unit,
    onViewReleaseNotes: (String) -> Unit,
    onDismissUpdateDialog: () -> Unit,
) {
    var clockText by remember { mutableStateOf(formatCurrentClock()) }
    LaunchedEffect(Unit) {
        while (true) {
            clockText = formatCurrentClock()
            delay(15_000L)
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("iptv_root_screen"),
    ) {
        val isWide = maxWidth >= 680.dp

        Column(modifier = Modifier.fillMaxSize()) {
            // Top IPTV Broadcast Header
            IptvTopBar(
                state = state,
                isWide = isWide,
                clockText = clockText,
                isServerRunning = isServerRunning,
                onBrandHome = { onSelectTab(IptvTab.CHANNELS) },
                onToggleGuide = {
                    onSelectTab(if (state.activeTab == IptvTab.TV_GUIDE) IptvTab.CHANNELS else IptvTab.TV_GUIDE)
                },
                onToggleLang = onToggleLangStrip,
                onToggleSearch = onToggleSearch,
                onSearchQueryChange = onSearchQueryChange,
                onOpenServer = onOpenServer,
                onCheckUpdate = onCheckUpdate,
                onRefresh = onRefresh,
            )

            // Mobile Horizontal Groups Strip (when portrait)
            if (!isWide) {
                MobileCategoryStrip(
                    state = state,
                    onSelectCategory = onSelectCategory,
                )
            }

            // Expandable Language Strip
            if (state.isLangStripOpen && state.languages.isNotEmpty()) {
                LanguageFilterStrip(
                    languages = state.languages,
                    selectedLanguage = state.selectedLanguage,
                    onSelectLanguage = onSelectLanguage,
                )
            }

            // Auto-Update Banner
            val updateInfo = state.updateInfo
            if (state.showUpdateBanner && updateInfo != null && updateInfo.updateAvailable) {
                UpdateAvailableBanner(
                    title = "Update Ready: v${updateInfo.latestVersionName}",
                    subtitle = updateInfo.releaseNotes.ifBlank { "Tap Update to install the latest PlusTV APK" },
                    onUpdateNow = { onDownloadUpdate(updateInfo.apkUrl) },
                    onDismiss = onDismissUpdateBanner,
                )
            }

            // Main IPTV Content Area
            Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
                // Pane 1: Left IPTV Groups Rail (Fire TV / Landscape)
                if (isWide) {
                    IptvGroupSidebar(
                        state = state,
                        onSelectAll = {
                            onSelectTab(IptvTab.CHANNELS)
                            onSelectCategory("All")
                        },
                        onSelectFavorites = { onSelectTab(IptvTab.FAVORITES) },
                        onSelectRecents = { onSelectTab(IptvTab.RECENTS) },
                        onSelectCategory = onSelectCategory,
                        modifier = Modifier.width(214.dp),
                    )
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(ObsidianOutline.copy(alpha = 0.45f)),
                    )
                }

                // Pane 2: Center Numbered Channel List / TV Guide
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(ObsidianBg),
                ) {
                    ChannelListSubBar(state = state)

                    when {
                        state.isLoading && state.allChannels.isEmpty() -> {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(color = ElectricCrimson)
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Text(
                                        text = "Loading PlusTV IPTV channels…",
                                        color = TextSecondary,
                                        fontSize = 13.sp,
                                    )
                                }
                            }
                        }

                        state.errorMessage != null && state.allChannels.isEmpty() -> {
                            EmptyStateCard(
                                title = "Playlist Unavailable",
                                description = state.errorMessage,
                                actionLabel = "Retry Connection",
                                onAction = onRefresh,
                            )
                        }

                        state.filteredChannels.isEmpty() -> {
                            val title = when (state.activeTab) {
                                IptvTab.FAVORITES -> "No Favorite Channels Yet"
                                IptvTab.RECENTS -> "No Recent Channels Yet"
                                else -> "No Channels Found"
                            }
                            val desc = when (state.activeTab) {
                                IptvTab.FAVORITES -> "Press ★ Save on any channel to pin it to Favorites."
                                else -> "Try clearing your search or choosing All Channels."
                            }
                            EmptyStateCard(
                                title = title,
                                description = desc,
                                actionLabel = "Show All Channels",
                                onAction = onResetFilters,
                            )
                        }

                        else -> {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("iptv_channel_list"),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                items(
                                    items = state.filteredChannels,
                                    key = { "${it.number}_${it.channel.stableKey}" },
                                ) { item ->
                                    val epg = IptvViewModel.lookupEpg(item.channel, state.epgSummary)
                                    val isFav = state.favoriteKeys.contains(item.channel.stableKey)
                                    val isSelected = state.inspectedChannel?.channel?.stableKey == item.channel.stableKey

                                    if (state.activeTab == IptvTab.TV_GUIDE) {
                                        IptvGuideRow(
                                            item = item,
                                            epg = epg,
                                            onFocused = { onFocusChannel(item) },
                                            onPlay = { onPlayChannel(item.channel) },
                                            onOpenEpg = { onOpenEpgModal(item) },
                                        )
                                    } else {
                                        IptvChannelRow(
                                            item = item,
                                            epg = epg,
                                            isFavorite = isFav,
                                            isSelected = isSelected,
                                            isWide = isWide,
                                            onFocused = { onFocusChannel(item) },
                                            onPlay = { onPlayChannel(item.channel) },
                                            onOpenEpg = { onOpenEpgModal(item) },
                                            onToggleFavorite = { onToggleFavorite(item.channel) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Pane 3: Right Live EPG Inspector (Fire TV / Landscape)
                if (isWide) {
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(ObsidianOutline.copy(alpha = 0.45f)),
                    )
                    val inspected = state.inspectedChannel
                    val inspectedEpg = inspected?.let { IptvViewModel.lookupEpg(it.channel, state.epgSummary) }
                    val inspectedFav = inspected != null && state.favoriteKeys.contains(inspected.channel.stableKey)
                    IptvInspectorPane(
                        item = inspected,
                        epg = inspectedEpg,
                        isFavorite = inspectedFav,
                        dayOffset = state.inspectorDayOffset,
                        programs = state.inspectorPrograms,
                        isLoading = state.isInspectorEpgLoading,
                        onPlay = onPlayChannel,
                        onToggleFavorite = onToggleFavorite,
                        onSelectDayOffset = onSelectInspectorDayOffset,
                        modifier = Modifier.width(308.dp),
                    )
                }
            }

            // Portrait Mobile Bottom Navigation Bar
            if (!isWide) {
                MobileBottomNavBar(
                    activeTab = state.activeTab,
                    favoriteCount = state.favoriteKeys.size,
                    isServerRunning = isServerRunning,
                    onSelectTab = onSelectTab,
                    onOpenServer = onOpenServer,
                )
            }
        }

        // Modal 3-Day EPG Drawer
        val modalCh = state.modalEpgChannel
        if (modalCh != null) {
            IptvEpgModalDialog(
                item = modalCh,
                dayOffset = state.modalDayOffset,
                programs = state.modalPrograms,
                isLoading = state.isModalEpgLoading,
                onSelectDayOffset = onSelectModalDayOffset,
                onPlay = {
                    onCloseEpgModal()
                    onPlayChannel(modalCh.channel)
                },
                onRetry = onRetryModalEpg,
                onDismiss = onCloseEpgModal,
            )
        }

        // Material 3 App Update Dialog
        val dialogUpdate = state.updateInfo
        if (state.showUpdateDialog && dialogUpdate != null && dialogUpdate.updateAvailable) {
            IptvAppUpdateDialog(
                info = dialogUpdate,
                onUpdateNow = {
                    onDismissUpdateDialog()
                    onDownloadUpdate(dialogUpdate.apkUrl)
                },
                onViewReleaseNotes = { onViewReleaseNotes(dialogUpdate.releasePageUrl) },
                onDismiss = onDismissUpdateDialog,
            )
        }

        // Floating Toast Feedback
        val toast = state.toastMessage
        if (!toast.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (isWide) 18.dp else 72.dp, start = 16.dp, end = 16.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(ObsidianSurfaceHigh)
                    .border(1.dp, ElectricCrimson.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(
                    text = toast,
                    color = TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun IptvTopBar(
    state: IptvUiState,
    isWide: Boolean,
    clockText: String,
    isServerRunning: Boolean,
    onBrandHome: () -> Unit,
    onToggleGuide: () -> Unit,
    onToggleLang: () -> Unit,
    onToggleSearch: (Boolean) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onOpenServer: () -> Unit,
    onCheckUpdate: () -> Unit,
    onRefresh: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(IptvHeaderBg),
    ) {
        if (state.isSearchOpen) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TopBarIconBtn(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Close search",
                    onClick = { onToggleSearch(false) },
                )
                Spacer(modifier = Modifier.width(6.dp))
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(38.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(ObsidianSurfaceHigh)
                        .border(1.dp, ElectricCrimson.copy(alpha = 0.55f), RoundedCornerShape(9.dp))
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        if (state.searchQuery.isEmpty()) {
                            Text(
                                text = "Search channel #, name, live show, sports…",
                                color = TextMuted,
                                fontSize = 13.sp,
                                maxLines = 1,
                            )
                        }
                        BasicTextField(
                            value = state.searchQuery,
                            onValueChange = onSearchQueryChange,
                            singleLine = true,
                            textStyle = TextStyle(
                                color = TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                            cursorBrush = SolidColor(ElectricCrimson),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("search_input"),
                        )
                    }
                    if (state.searchQuery.isNotEmpty()) {
                        TopBarIconBtn(
                            icon = Icons.Rounded.Close,
                            contentDescription = "Clear search",
                            onClick = { onSearchQueryChange("") },
                        )
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // Brand + Signal Status
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(onClick = onBrandHome),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(Brush.linearGradient(listOf(BroadcastCyan, Color(0xFF0284C7))))
                            .border(1.dp, ElectricCrimson.copy(alpha = 0.55f), RoundedCornerShape(9.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "PlusTV",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(9.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Plus",
                                color = TextPrimary,
                                fontSize = 16.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                            Text(
                                text = "TV",
                                color = ElectricCrimson,
                                fontSize = 16.5.sp,
                                fontWeight = FontWeight.ExtraBold,
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            SmallPillTag(
                                text = "IPTV",
                                bg = ElectricCrimson.copy(alpha = 0.16f),
                                border = ElectricCrimson.copy(alpha = 0.45f),
                                fg = ElectricCrimson,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(EmeraldLive),
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = state.syncStatus,
                                color = TextSecondary,
                                fontSize = 10.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Right Controls
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isWide) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(ObsidianSurfaceHigh)
                                .border(1.dp, ObsidianOutline.copy(alpha = 0.5f), RoundedCornerShape(7.dp))
                                .padding(horizontal = 9.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = clockText,
                                color = ElectricCrimson,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = JetBrainsMonoFontFamily,
                            )
                        }
                    }

                    TopBarPillBtn(
                        label = "EPG",
                        isActive = state.activeTab == IptvTab.TV_GUIDE,
                        onClick = onToggleGuide,
                        testTag = "top_epg_btn",
                    )

                    TopBarPillBtn(
                        label = if (state.selectedLanguage == "All") "Lang" else state.selectedLanguage,
                        isActive = state.isLangStripOpen || state.selectedLanguage != "All",
                        onClick = onToggleLang,
                        testTag = "top_lang_btn",
                    )

                    TopBarIconBtn(
                        icon = Icons.Rounded.Search,
                        contentDescription = "Search channels",
                        onClick = { onToggleSearch(true) },
                        testTag = "top_search_btn",
                    )

                    TopBarIconBtn(
                        icon = Icons.Rounded.Computer,
                        contentDescription = "Web and VLC Server",
                        badgeColor = if (isServerRunning) EmeraldLive else null,
                        onClick = onOpenServer,
                        testTag = "top_server_btn",
                    )

                    TopBarIconBtn(
                        icon = Icons.Rounded.SystemUpdate,
                        contentDescription = "Check for app updates",
                        badgeColor = if (state.updateInfo?.updateAvailable == true) IptvLiveRed else null,
                        onClick = onCheckUpdate,
                        testTag = "top_update_btn",
                    )

                    TopBarIconBtn(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "Refresh IPTV playlist",
                        onClick = onRefresh,
                        testTag = "top_refresh_btn",
                    )
                }
            }
        }
        HorizontalDivider(color = ObsidianOutline.copy(alpha = 0.45f))
    }
}

@Composable
private fun TopBarPillBtn(
    label: String,
    isActive: Boolean,
    onClick: () -> Unit,
    testTag: String = "",
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier = Modifier
            .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier)
            .height(32.dp)
            .clip(shape)
            .background(if (isActive) BroadcastCyan else ObsidianSurfaceHigh, shape)
            .border(
                width = if (isFocused) 2.dp else 1.dp,
                color = if (isFocused || isActive) ElectricCrimson else ObsidianOutline.copy(alpha = 0.5f),
                shape = shape,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun TopBarIconBtn(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    badgeColor: Color? = null,
    testTag: String = "",
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier = Modifier
            .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier)
            .size(36.dp)
            .clip(shape)
            .background(if (isFocused) ObsidianSurfaceBright else Color.Transparent, shape)
            .border(
                width = if (isFocused) 2.dp else 0.dp,
                color = if (isFocused) ElectricCrimson else Color.Transparent,
                shape = shape,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = TextPrimary,
            modifier = Modifier.size(19.dp),
        )
        if (badgeColor != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 6.dp, end = 5.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(badgeColor)
                    .border(1.dp, IptvHeaderBg, CircleShape),
            )
        }
    }
}

@Composable
private fun MobileCategoryStrip(
    state: IptvUiState,
    onSelectCategory: (String) -> Unit,
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .background(ObsidianSurface),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        item(key = "m_all") {
            val active = state.activeTab != IptvTab.FAVORITES && state.activeTab != IptvTab.RECENTS &&
                state.selectedCategory == "All"
            FilterChipPill(
                text = "All (${state.allChannels.size})",
                isActive = active,
                onClick = { onSelectCategory("All") },
            )
        }
        items(state.groups, key = { "m_${it.name}" }) { grp ->
            val active = state.activeTab != IptvTab.FAVORITES && state.activeTab != IptvTab.RECENTS &&
                state.selectedCategory == grp.name
            FilterChipPill(
                text = "${grp.name} (${grp.count})",
                isActive = active,
                onClick = { onSelectCategory(grp.name) },
            )
        }
    }
    HorizontalDivider(color = ObsidianOutline.copy(alpha = 0.4f))
}

@Composable
private fun LanguageFilterStrip(
    languages: List<GroupCount>,
    selectedLanguage: String,
    onSelectLanguage: (String) -> Unit,
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF0B1220)),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        item(key = "lang_all") {
            FilterChipPill(
                text = "All Languages",
                isActive = selectedLanguage == "All",
                onClick = { onSelectLanguage("All") },
            )
        }
        items(languages, key = { "lang_${it.name}" }) { lang ->
            FilterChipPill(
                text = "${lang.name} (${lang.count})",
                isActive = selectedLanguage == lang.name,
                onClick = { onSelectLanguage(lang.name) },
            )
        }
    }
    HorizontalDivider(color = ObsidianOutline.copy(alpha = 0.4f))
}

@Composable
private fun FilterChipPill(
    text: String,
    isActive: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(shape)
            .background(if (isActive) BroadcastCyan else ObsidianSurfaceHigh, shape)
            .border(
                width = if (isFocused) 2.dp else 1.dp,
                color = if (isFocused || isActive) ElectricCrimson else ObsidianOutline.copy(alpha = 0.5f),
                shape = shape,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (isActive || isFocused) Color.White else TextSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun UpdateAvailableBanner(
    title: String,
    subtitle: String,
    onUpdateNow: () -> Unit,
    onDismiss: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(
                Brush.horizontalGradient(
                    listOf(BroadcastCyan.copy(alpha = 0.30f), ElectricCrimson.copy(alpha = 0.16f))
                )
            )
            .border(1.dp, ElectricCrimson.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(text = title, color = TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold)
            Text(
                text = subtitle,
                color = Color(0xFFCBD5E1),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IptvActionPillButton(text = "Update", isPrimary = true, onClick = onUpdateNow)
        Spacer(modifier = Modifier.width(6.dp))
        IptvActionPillButton(text = "✕", isPrimary = false, onClick = onDismiss)
    }
}

@Composable
private fun ChannelListSubBar(state: IptvUiState) {
    val heading = when (state.activeTab) {
        IptvTab.TV_GUIDE -> "TV Guide • Live EPG"
        IptvTab.FAVORITES -> "★ Favorite Channels"
        IptvTab.RECENTS -> "◷ Recently Watched"
        IptvTab.CHANNELS -> if (state.selectedCategory == "All") "All Channels" else state.selectedCategory
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(ObsidianSurface.copy(alpha = 0.78f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = heading,
                color = TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(ElectricCrimson.copy(alpha = 0.16f))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(
                    text = "${state.filteredChannels.size} CH",
                    color = ElectricCrimson,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    fontFamily = JetBrainsMonoFontFamily,
                )
            }
        }
        val epgLabel = when {
            state.isEpgSyncing -> "Syncing EPG…"
            state.epgChannelCount > 0 -> "EPG Active • ${state.epgChannelCount} CH"
            else -> "IPTV Ready"
        }
        Text(
            text = epgLabel,
            color = TextSecondary,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
    HorizontalDivider(color = ObsidianOutline.copy(alpha = 0.4f))
}

@Composable
private fun EmptyStateCard(
    title: String,
    description: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(ObsidianSurface)
                .border(1.dp, ObsidianOutline.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(text = title, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(modifier = Modifier.height(6.dp))
            Text(text = description, color = TextSecondary, fontSize = 12.5.sp)
            Spacer(modifier = Modifier.height(14.dp))
            IptvActionPillButton(text = actionLabel, isPrimary = true, onClick = onAction)
        }
    }
}

@Composable
private fun MobileBottomNavBar(
    activeTab: IptvTab,
    favoriteCount: Int,
    isServerRunning: Boolean,
    onSelectTab: (IptvTab) -> Unit,
    onOpenServer: () -> Unit,
) {
    HorizontalDivider(color = ObsidianOutline.copy(alpha = 0.45f))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
            .background(IptvHeaderBg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BottomNavItem(
            icon = Icons.Rounded.LiveTv,
            label = "Channels",
            isActive = activeTab == IptvTab.CHANNELS || activeTab == IptvTab.RECENTS,
            onClick = { onSelectTab(IptvTab.CHANNELS) },
            modifier = Modifier.weight(1f),
        )
        BottomNavItem(
            icon = Icons.Rounded.CalendarMonth,
            label = "TV Guide",
            isActive = activeTab == IptvTab.TV_GUIDE,
            onClick = { onSelectTab(IptvTab.TV_GUIDE) },
            modifier = Modifier.weight(1f),
        )
        BottomNavItem(
            icon = Icons.Rounded.Star,
            label = if (favoriteCount > 0) "Fav ($favoriteCount)" else "Favorites",
            isActive = activeTab == IptvTab.FAVORITES,
            onClick = { onSelectTab(IptvTab.FAVORITES) },
            modifier = Modifier.weight(1f),
        )
        BottomNavItem(
            icon = Icons.Rounded.Computer,
            label = if (isServerRunning) "Web ON" else "Web / VLC",
            isActive = isServerRunning,
            onClick = onOpenServer,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun BottomNavItem(
    icon: ImageVector,
    label: String,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (isActive) ElectricCrimson else TextMuted,
            modifier = Modifier.size(21.dp),
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            color = if (isActive) ElectricCrimson else TextMuted,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

private fun formatCurrentClock(): String {
    val fmt = SimpleDateFormat("hh:mm a", Locale.US)
    return fmt.format(Date())
}
