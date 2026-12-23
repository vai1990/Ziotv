package com.example.iptv

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LiveTv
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
import androidx.compose.ui.draw.scale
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
import com.example.ui.theme.EmeraldLive
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.VistaarAccent
import com.example.ui.theme.VistaarBg
import com.example.ui.theme.VistaarDim
import com.example.ui.theme.VistaarGlass
import com.example.ui.theme.VistaarHair
import com.example.ui.theme.VistaarInk
import com.example.ui.theme.VistaarLive
import com.example.ui.theme.VistaarMuted
import com.example.ui.theme.VistaarSel
import com.example.ui.theme.VistaarSurface
import com.example.ui.theme.VistaarSurface2
import com.example.ui.theme.VistaarText
import com.example.ui.theme.VistaarText2
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    onSetLiveByGenre: (Boolean) -> Unit,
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
    var clockText by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val fmt = SimpleDateFormat("h:mm a", Locale.getDefault())
        while (true) {
            clockText = fmt.format(Date())
            delay(20_000L)
        }
    }

    val accentForGlow = remember(state.inspectedChannel, state.activeTab) {
        val seed = state.inspectedChannel?.let { "${it.channel.id}_${it.channel.name}" } ?: "plustv"
        vistaarAccentForSeed(seed)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(VistaarBg)
            .statusBarsPadding(),
    ) {
        val isWide = maxWidth >= 720.dp
        val isUltraWide = maxWidth >= 920.dp

        // Subtle Vistaar ambient glow fading smoothly left into near-black
        if (state.activeTab == IptvTab.CHANNELS || state.activeTab == IptvTab.HOME) {
            VistaarAmbientGlow(
                accentColor = accentForGlow,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Column(modifier = Modifier.fillMaxSize()) {
            // Vistaar floating frosted glass pill header
            VistaarTopHeader(
                state = state,
                isWide = isWide,
                isServerRunning = isServerRunning,
                clockText = clockText,
                onSelectTab = onSelectTab,
                onToggleSearch = onToggleSearch,
                onSearchQueryChange = onSearchQueryChange,
                onOpenServer = onOpenServer,
                onRefresh = onRefresh,
                onCheckUpdate = onCheckUpdate,
            )

            // Compact inline update banner (matches Vistaar calm pill surface)
            val updateInfo = state.updateInfo
            if (state.showUpdateBanner && updateInfo != null && updateInfo.updateAvailable) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (isWide) 28.dp else 14.dp, vertical = 4.dp)
                        .clip(CircleShape)
                        .background(VistaarSurface)
                        .border(1.dp, VistaarAccent.copy(alpha = 0.45f), CircleShape)
                        .padding(start = 14.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SystemUpdate,
                            contentDescription = null,
                            tint = VistaarAccent,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "PlusTV v${updateInfo.latestVersionName} available",
                            color = VistaarText,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        VistaarPillButton(
                            text = "Update",
                            isPrimary = true,
                            onClick = onCheckUpdate,
                            height = 28.dp,
                            testTag = "update_banner_btn",
                        )
                        VistaarCircleIconButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "Dismiss update",
                            onClick = onDismissUpdateBanner,
                            size = 28.dp,
                        )
                    }
                }
            }

            // Main content area
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when {
                    state.isLoading && state.allChannels.isEmpty() -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator(
                                    color = VistaarAccent,
                                    strokeWidth = 2.5.dp,
                                    modifier = Modifier.size(30.dp),
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                Text(
                                    text = "Loading PlusTV…",
                                    color = VistaarText,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }

                    state.errorMessage != null && state.allChannels.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(24.dp))
                                    .background(VistaarSurface)
                                    .border(1.dp, VistaarHair, RoundedCornerShape(24.dp))
                                    .padding(24.dp),
                            ) {
                                Text(
                                    text = "Playlist Unavailable",
                                    color = VistaarText,
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = state.errorMessage,
                                    color = VistaarMuted,
                                    fontSize = 12.5.sp,
                                )
                                Spacer(modifier = Modifier.height(16.dp))
                                VistaarPillButton(
                                    text = "Retry",
                                    isPrimary = true,
                                    onClick = onRefresh,
                                )
                            }
                        }
                    }

                    state.activeTab == IptvTab.HOME -> {
                        VistaarHomeView(
                            state = state,
                            isWide = isWide,
                            onPlayChannel = onPlayChannel,
                            onToggleFavorite = onToggleFavorite,
                            onOpenEpg = onOpenEpgModal,
                            onBrowseCategory = { cat ->
                                onSetLiveByGenre(true)
                                onSelectCategory(cat)
                                onSelectTab(IptvTab.CHANNELS)
                            },
                            onGoLiveTv = { onSelectTab(IptvTab.CHANNELS) },
                        )
                    }

                    state.activeTab == IptvTab.HD -> {
                        VistaarHdView(
                            state = state,
                            isWide = isWide,
                            onPlayChannel = onPlayChannel,
                        )
                    }

                    state.activeTab == IptvTab.FAVORITES || state.activeTab == IptvTab.RECENTS -> {
                        VistaarFavoritesView(
                            state = state,
                            isWide = isWide,
                            onPlayChannel = onPlayChannel,
                            onGoLiveTv = { onSelectTab(IptvTab.CHANNELS) },
                        )
                    }

                    state.activeTab == IptvTab.TV_GUIDE -> {
                        VistaarGuideBody(
                            state = state,
                            isWide = isWide,
                            onPlayChannel = onPlayChannel,
                            onOpenEpg = onOpenEpgModal,
                            onToggleFavorite = onToggleFavorite,
                            onResetFilters = onResetFilters,
                        )
                    }

                    else -> {
                        // Vistaar 3-pane Live TV workspace
                        if (isWide) {
                            Row(modifier = Modifier.fillMaxSize()) {
                                IptvGroupSidebar(
                                    liveByGenre = state.liveByGenre,
                                    groups = state.groups,
                                    languages = state.languages,
                                    totalCount = state.allChannels.size,
                                    favCount = state.favoriteKeys.size,
                                    selectedCategory = state.selectedCategory,
                                    selectedLanguage = state.selectedLanguage,
                                    activeTab = state.activeTab,
                                    onToggleMode = onSetLiveByGenre,
                                    onSelectCategory = onSelectCategory,
                                    onSelectLanguage = onSelectLanguage,
                                    onSelectFavorites = { onSelectTab(IptvTab.FAVORITES) },
                                    modifier = Modifier.width(if (isUltraWide) 208.dp else 184.dp),
                                )
                                Box(
                                    modifier = Modifier
                                        .weight(1.05f)
                                        .fillMaxHeight(),
                                ) {
                                    VistaarChannelList(
                                        state = state,
                                        isWide = true,
                                        onPlayChannel = onPlayChannel,
                                        onFocusChannel = onFocusChannel,
                                        onToggleFavorite = onToggleFavorite,
                                        onOpenEpg = onOpenEpgModal,
                                        onResetFilters = onResetFilters,
                                    )
                                }
                                IptvInspectorPane(
                                    item = state.inspectedChannel,
                                    epg = state.inspectedChannel?.let {
                                        IptvViewModel.lookupEpg(it.channel, state.epgSummary)
                                    },
                                    isFavorite = state.inspectedChannel?.let {
                                        state.favoriteKeys.contains(it.channel.stableKey)
                                    } ?: false,
                                    dayOffset = state.inspectorDayOffset,
                                    programs = state.inspectorPrograms,
                                    isLoading = state.isInspectorEpgLoading,
                                    onPlay = {
                                        state.inspectedChannel?.let { onPlayChannel(it.channel) }
                                    },
                                    onToggleFavorite = {
                                        state.inspectedChannel?.let { onToggleFavorite(it.channel) }
                                    },
                                    onOpenFullSchedule = {
                                        state.inspectedChannel?.let { onOpenEpgModal(it) }
                                    },
                                    onSelectDayOffset = onSelectInspectorDayOffset,
                                    modifier = Modifier.weight(0.95f),
                                )
                            }
                        } else {
                            Column(modifier = Modifier.fillMaxSize()) {
                                // Mobile category chip strip
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    item {
                                        VistaarPillButton(
                                            text = "All",
                                            isSelected = state.selectedCategory == "All",
                                            onClick = { onSelectCategory("All") },
                                            height = 32.dp,
                                        )
                                    }
                                    items(state.groups, key = { "mob_${it.name}" }) { grp ->
                                        VistaarPillButton(
                                            text = grp.name,
                                            isSelected = state.selectedCategory == grp.name,
                                            onClick = { onSelectCategory(grp.name) },
                                            height = 32.dp,
                                        )
                                    }
                                }
                                VistaarChannelList(
                                    state = state,
                                    isWide = false,
                                    onPlayChannel = onPlayChannel,
                                    onFocusChannel = onFocusChannel,
                                    onToggleFavorite = onToggleFavorite,
                                    onOpenEpg = onOpenEpgModal,
                                    onResetFilters = onResetFilters,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }

            // Frosted floating bottom pill nav for portrait phones
            if (!isWide) {
                VistaarMobileBottomNav(
                    activeTab = state.activeTab,
                    onSelectTab = onSelectTab,
                    modifier = Modifier.navigationBarsPadding(),
                )
            }
        }

        // Quiet floating toast pill
        if (state.toastMessage != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (isWide) 24.dp else 78.dp)
                    .clip(CircleShape)
                    .background(VistaarText)
                    .padding(horizontal = 18.dp, vertical = 9.dp),
            ) {
                Text(
                    text = state.toastMessage,
                    color = VistaarInk,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        // Full 3-day EPG schedule modal
        state.modalEpgChannel?.let { ch ->
            IptvEpgModalDialog(
                item = ch,
                dayOffset = state.modalDayOffset,
                programs = state.modalPrograms,
                isLoading = state.isModalEpgLoading,
                onSelectDayOffset = onSelectModalDayOffset,
                onPlay = {
                    onCloseEpgModal()
                    onPlayChannel(ch.channel)
                },
                onRetry = onRetryModalEpg,
                onDismiss = onCloseEpgModal,
            )
        }

        // App auto-update dialog
        if (state.showUpdateDialog && state.updateInfo != null && state.updateInfo.updateAvailable) {
            val info = state.updateInfo
            IptvAppUpdateDialog(
                info = info,
                onUpdateNow = {
                    onDismissUpdateDialog()
                    onDownloadUpdate(info.apkUrl)
                },
                onViewReleaseNotes = { onViewReleaseNotes(info.releasePageUrl) },
                onDismiss = onDismissUpdateDialog,
            )
        }
    }
}

@Composable
private fun VistaarTopHeader(
    state: IptvUiState,
    isWide: Boolean,
    isServerRunning: Boolean,
    clockText: String,
    onSelectTab: (IptvTab) -> Unit,
    onToggleSearch: (Boolean) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onOpenServer: () -> Unit,
    onRefresh: () -> Unit,
    onCheckUpdate: () -> Unit,
) {
    val hasUpdate = state.updateInfo?.updateAvailable == true

    if (isWide) {
        // Exact Vistaar TV header: Brand left · Frosted Glass Nav Pill center · Clock + Glass Icons right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            VistaarBrandLockup(compact = false)

            if (state.isSearchOpen) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 24.dp)
                        .height(44.dp)
                        .clip(CircleShape)
                        .background(VistaarGlass)
                        .border(1.dp, VistaarAccent.copy(alpha = 0.6f), CircleShape)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = VistaarAccent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    BasicTextField(
                        value = state.searchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(color = VistaarText, fontSize = 14.sp),
                        cursorBrush = SolidColor(VistaarAccent),
                        decorationBox = { inner ->
                            if (state.searchQuery.isEmpty()) {
                                Text(
                                    text = "Search channels, shows, or numbers…",
                                    color = VistaarDim,
                                    fontSize = 13.5.sp,
                                )
                            }
                            inner()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("search_input"),
                    )
                    VistaarCircleIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Close search",
                        onClick = { onToggleSearch(false) },
                        size = 30.dp,
                    )
                }
            } else {
                // Iconic centered frosted glass pill capsule
                Row(
                    modifier = Modifier
                        .height(44.dp)
                        .clip(CircleShape)
                        .background(VistaarGlass)
                        .border(1.dp, VistaarHair, CircleShape)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    VistaarCircleIconButton(
                        icon = Icons.Rounded.Search,
                        contentDescription = "Search",
                        onClick = { onToggleSearch(true) },
                        size = 36.dp,
                        testTag = "nav_search_btn",
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    VistaarNavTab("Home", state.activeTab == IptvTab.HOME, "tab_home") {
                        onSelectTab(IptvTab.HOME)
                    }
                    VistaarNavTab("Live TV", state.activeTab == IptvTab.CHANNELS, "tab_live") {
                        onSelectTab(IptvTab.CHANNELS)
                    }
                    VistaarNavTab("HD", state.activeTab == IptvTab.HD, "tab_hd") {
                        onSelectTab(IptvTab.HD)
                    }
                    VistaarNavTab("Guide", state.activeTab == IptvTab.TV_GUIDE, "tab_guide") {
                        onSelectTab(IptvTab.TV_GUIDE)
                    }
                    VistaarNavTab("Favourites", state.activeTab == IptvTab.FAVORITES, "tab_fav") {
                        onSelectTab(IptvTab.FAVORITES)
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (clockText.isNotBlank()) {
                    Text(
                        text = clockText,
                        color = VistaarText2,
                        fontSize = 13.sp,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                }
                VistaarCircleIconButton(
                    icon = Icons.Rounded.Computer,
                    contentDescription = "Web & VLC Server",
                    onClick = onOpenServer,
                    size = 38.dp,
                    badgeColor = if (isServerRunning) EmeraldLive else null,
                    testTag = "server_btn",
                )
                VistaarCircleIconButton(
                    icon = Icons.Rounded.SystemUpdate,
                    contentDescription = "Check Updates",
                    onClick = onCheckUpdate,
                    size = 38.dp,
                    badgeColor = if (hasUpdate) VistaarLive else null,
                    testTag = "update_btn",
                )
                VistaarCircleIconButton(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = "Refresh Playlist & EPG",
                    onClick = onRefresh,
                    size = 38.dp,
                    testTag = "refresh_btn",
                )
            }
        }
    } else {
        // Compact phone portrait header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                VistaarBrandLockup(compact = true)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    VistaarCircleIconButton(
                        icon = if (state.isSearchOpen) Icons.Rounded.Close else Icons.Rounded.Search,
                        contentDescription = "Search",
                        onClick = { onToggleSearch(!state.isSearchOpen) },
                        size = 38.dp,
                    )
                    VistaarCircleIconButton(
                        icon = Icons.Rounded.Computer,
                        contentDescription = "Server",
                        onClick = onOpenServer,
                        size = 38.dp,
                        badgeColor = if (isServerRunning) EmeraldLive else null,
                    )
                    VistaarCircleIconButton(
                        icon = Icons.Rounded.Refresh,
                        contentDescription = "Refresh",
                        onClick = onRefresh,
                        size = 38.dp,
                        badgeColor = if (hasUpdate) VistaarLive else null,
                    )
                }
            }
            if (state.isSearchOpen) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .clip(CircleShape)
                        .background(VistaarSurface)
                        .border(1.dp, VistaarAccent.copy(alpha = 0.55f), CircleShape)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Search, null, tint = VistaarAccent, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    BasicTextField(
                        value = state.searchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(color = VistaarText, fontSize = 14.sp),
                        cursorBrush = SolidColor(VistaarAccent),
                        decorationBox = { inner ->
                            if (state.searchQuery.isEmpty()) {
                                Text("Search channels or shows…", color = VistaarDim, fontSize = 13.5.sp)
                            }
                            inner()
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun VistaarNavTab(
    label: String,
    isActive: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.04f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "nav_tab_scale",
    )

    val bg = when {
        isFocused -> VistaarText
        isActive -> VistaarSel
        else -> Color.Transparent
    }
    val fg = when {
        isFocused -> VistaarInk
        isActive -> VistaarText
        else -> VistaarMuted
    }

    Box(
        modifier = Modifier
            .testTag(testTag)
            .scale(scale)
            .height(34.dp)
            .clip(CircleShape)
            .background(bg, CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 15.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 13.sp,
            fontWeight = if (isActive || isFocused) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun VistaarChannelList(
    state: IptvUiState,
    isWide: Boolean,
    onPlayChannel: (Channel) -> Unit,
    onFocusChannel: (NumberedChannel) -> Unit,
    onToggleFavorite: (Channel) -> Unit,
    onOpenEpg: (NumberedChannel) -> Unit,
    onResetFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val list = state.filteredChannels
    if (list.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("No channels found", color = VistaarText, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.height(6.dp))
                VistaarPillButton(text = "Reset filters", onClick = onResetFilters, height = 36.dp)
            }
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = if (isWide) 8.dp else 14.dp,
            end = if (isWide) 8.dp else 14.dp,
            top = 8.dp,
            bottom = 18.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        items(list, key = { "ch_${it.channel.stableKey}" }) { item ->
            IptvChannelRow(
                item = item,
                epg = IptvViewModel.lookupEpg(item.channel, state.epgSummary),
                isFavorite = state.favoriteKeys.contains(item.channel.stableKey),
                isSelected = state.inspectedChannel?.channel?.stableKey == item.channel.stableKey,
                isWide = isWide,
                onFocused = { onFocusChannel(item) },
                onClick = { onPlayChannel(item.channel) },
                onToggleFavorite = { onToggleFavorite(item.channel) },
                onOpenEpg = { onOpenEpg(item) },
            )
        }
    }
}

@Composable
private fun VistaarGuideBody(
    state: IptvUiState,
    isWide: Boolean,
    onPlayChannel: (Channel) -> Unit,
    onOpenEpg: (NumberedChannel) -> Unit,
    onToggleFavorite: (Channel) -> Unit,
    onResetFilters: () -> Unit,
) {
    val list = state.filteredChannels
    val sidePad = if (isWide) 28.dp else 14.dp
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = sidePad, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = "TV Guide",
                    color = VistaarText,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Tap any channel for full 3-day schedule",
                    color = VistaarMuted,
                    fontSize = 12.sp,
                )
            }
            Text(
                text = if (state.isEpgSyncing) "Syncing EPG…" else "${state.epgChannelCount} listings",
                color = VistaarAccent,
                fontSize = 12.sp,
                fontFamily = JetBrainsMonoFontFamily,
                fontWeight = FontWeight.Medium,
            )
        }
        HorizontalDivider(color = VistaarHair)
        if (list.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                VistaarPillButton(text = "Reset filters", onClick = onResetFilters)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = sidePad, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(list, key = { "gd_${it.channel.stableKey}" }) { item ->
                    IptvGuideRow(
                        item = item,
                        epg = IptvViewModel.lookupEpg(item.channel, state.epgSummary),
                        isFavorite = state.favoriteKeys.contains(item.channel.stableKey),
                        isWide = isWide,
                        onPlay = { onPlayChannel(item.channel) },
                        onOpenEpg = { onOpenEpg(item) },
                        onToggleFavorite = { onToggleFavorite(item.channel) },
                    )
                }
            }
        }
    }
}

@Composable
private fun VistaarMobileBottomNav(
    activeTab: IptvTab,
    onSelectTab: (IptvTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .clip(CircleShape)
            .background(VistaarSurface2.copy(alpha = 0.94f))
            .border(1.dp, VistaarHair, CircleShape)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MobileNavItem(Icons.Rounded.Home, "Home", activeTab == IptvTab.HOME) {
            onSelectTab(IptvTab.HOME)
        }
        MobileNavItem(Icons.Rounded.LiveTv, "Live", activeTab == IptvTab.CHANNELS) {
            onSelectTab(IptvTab.CHANNELS)
        }
        MobileNavItem(Icons.Rounded.Hd, "HD", activeTab == IptvTab.HD) {
            onSelectTab(IptvTab.HD)
        }
        MobileNavItem(Icons.Rounded.CalendarMonth, "Guide", activeTab == IptvTab.TV_GUIDE) {
            onSelectTab(IptvTab.TV_GUIDE)
        }
        MobileNavItem(Icons.Rounded.Star, "Favs", activeTab == IptvTab.FAVORITES) {
            onSelectTab(IptvTab.FAVORITES)
        }
    }
}

@Composable
private fun MobileNavItem(
    icon: ImageVector,
    label: String,
    isActive: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (isActive) VistaarSel else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (isActive) VistaarText else VistaarMuted,
            modifier = Modifier.size(19.dp),
        )
        Text(
            text = label,
            color = if (isActive) VistaarText else VistaarMuted,
            fontSize = 10.sp,
            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}
