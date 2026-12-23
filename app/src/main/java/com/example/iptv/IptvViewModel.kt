package com.example.iptv

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.stream.Channel
import com.example.stream.ChannelParser
import com.example.stream.ChannelRepository
import com.example.stream.EpgNowNext
import com.example.stream.EpgProgram
import com.example.stream.EpgRepository
import com.example.update.AppUpdateInfo
import com.example.update.AppUpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.Calendar
import java.util.Locale

enum class IptvTab {
    HOME,
    CHANNELS,
    HD,
    TV_GUIDE,
    FAVORITES,
    RECENTS,
}

data class NumberedChannel(
    val number: Int,
    val channel: Channel,
)

data class GroupCount(
    val name: String,
    val count: Int,
)

data class IptvUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val syncStatus: String = "Loading IPTV playlist…",
    val errorMessage: String? = null,
    val allChannels: List<NumberedChannel> = emptyList(),
    val filteredChannels: List<NumberedChannel> = emptyList(),
    val groups: List<GroupCount> = emptyList(),
    val languages: List<GroupCount> = emptyList(),
    val activeTab: IptvTab = IptvTab.HOME,
    val selectedCategory: String = "All",
    val selectedLanguage: String = "All",
    val liveByGenre: Boolean = true,
    val isLangStripOpen: Boolean = false,
    val isSearchOpen: Boolean = false,
    val searchQuery: String = "",
    val favoriteKeys: Set<String> = emptySet(),
    val recentKeys: List<String> = emptyList(),
    val epgSummary: Map<String, EpgNowNext> = emptyMap(),
    val epgChannelCount: Int = 0,
    val isEpgSyncing: Boolean = true,
    // Right EPG Inspector (Fire TV / Landscape)
    val inspectedChannel: NumberedChannel? = null,
    val inspectorDayOffset: Int = 0,
    val inspectorPrograms: List<EpgProgram> = emptyList(),
    val isInspectorEpgLoading: Boolean = false,
    // Modal EPG Drawer (Portrait / Explicit EPG button)
    val modalEpgChannel: NumberedChannel? = null,
    val modalDayOffset: Int = 0,
    val modalPrograms: List<EpgProgram> = emptyList(),
    val isModalEpgLoading: Boolean = false,
    // Auto-update
    val updateInfo: AppUpdateInfo? = null,
    val showUpdateDialog: Boolean = false,
    val showUpdateBanner: Boolean = false,
    val isCheckingUpdate: Boolean = false,
    val toastMessage: String? = null,
)

class IptvViewModel(application: Application) : AndroidViewModel(application) {

    private val channelRepository = ChannelRepository(application)
    private val epgRepository = EpgRepository(application)
    val appUpdateManager = AppUpdateManager(application)
    private val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _uiState = MutableStateFlow(IptvUiState())
    val uiState: StateFlow<IptvUiState> = _uiState.asStateFlow()

    private var inspectorJob: Job? = null
    private var modalJob: Job? = null
    private var toastJob: Job? = null
    private var dismissedVersionCode: Int = -1
    private var lastAutoSyncAtMs: Long = 0L

    init {
        loadSavedPrefs()
        loadInitialData()
        checkForUpdate(forceRefresh = false, userInitiated = false)
    }

    private fun loadSavedPrefs() {
        val favs = readStringList(KEY_FAVORITES).toSet()
        val recents = readStringList(KEY_RECENTS)
        _uiState.update { it.copy(favoriteKeys = favs, recentKeys = recents) }
    }

    private fun loadInitialData() {
        lastAutoSyncAtMs = System.currentTimeMillis()
        viewModelScope.launch {
            // 1. Instant local cache or bundled channel seed so Fire TV NEVER shows blank/loading forever
            val cached = withContext(Dispatchers.IO) {
                channelRepository.getCachedChannels()
            }
            if (cached.isNotEmpty()) {
                applyChannels(cached, status = "Syncing IPTV…", isLoading = false, error = null)
            }
            // 2. Refresh live playlist + live EPG in parallel
            launch { refreshChannelsFromNetwork(userInitiated = false) }
            launch { refreshEpgSummary(forceRefresh = false) }
        }
    }

    fun onAppResumed() {
        val now = System.currentTimeMillis()
        if ((now - lastAutoSyncAtMs) > AUTO_SYNC_INTERVAL_MS) {
            lastAutoSyncAtMs = now
            refreshAll(userInitiated = false)
            checkForUpdate(forceRefresh = false, userInitiated = false)
        }
    }

    fun refreshAll(userInitiated: Boolean = true) {
        lastAutoSyncAtMs = System.currentTimeMillis()
        viewModelScope.launch {
            launch { refreshChannelsFromNetwork(userInitiated = userInitiated) }
            launch { refreshEpgSummary(forceRefresh = userInitiated) }
        }
    }

    private suspend fun refreshChannelsFromNetwork(userInitiated: Boolean) {
        _uiState.update { it.copy(isRefreshing = true) }
        val result = withContext(Dispatchers.IO) {
            channelRepository.fetchRawJsonWithSource()
        }
        val parsed = withContext(Dispatchers.IO) {
            result.rawJson?.let { raw ->
                runCatching { ChannelParser.parseChannelList(raw) }.getOrDefault(emptyList())
            }.orEmpty()
        }

        if (parsed.isNotEmpty()) {
            val label = when (result.source) {
                "live" -> "IPTV Online"
                "cache" -> "Cached"
                else -> "Playlist"
            }
            applyChannels(parsed, status = "$label • ${parsed.size} CH", isLoading = false, error = null)
            if (userInitiated) {
                showToast("IPTV playlist & EPG refreshed (${parsed.size} CH)")
            }
        } else {
            val existingCount = _uiState.value.allChannels.size
            if (existingCount > 0) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        syncStatus = "Offline • $existingCount CH",
                    )
                }
                if (userInitiated) showToast("Using cached IPTV playlist")
            } else {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        syncStatus = "Offline",
                        errorMessage = "Could not load IPTV playlist" +
                            (result.errorDetail?.let { d -> " ($d)" } ?: "") +
                            ". Check internet and retry.",
                    )
                }
            }
        }
        _uiState.update { it.copy(isRefreshing = false) }
    }

    private suspend fun refreshEpgSummary(forceRefresh: Boolean) {
        _uiState.update { it.copy(isEpgSyncing = true) }
        val summary = runCatching {
            epgRepository.buildNowNextSummaryMap(forceRefresh = forceRefresh)
        }.getOrDefault(emptyMap())
        val numericCount = summary.keys.count { !it.startsWith("name:") }
        _uiState.update { state ->
            val updated = state.copy(
                epgSummary = summary,
                epgChannelCount = numericCount,
                isEpgSyncing = false,
            )
            recomputeFiltered(updated)
        }
        val inspected = _uiState.value.inspectedChannel
        if (inspected != null) {
            loadInspectorSchedule(inspected, _uiState.value.inspectorDayOffset, debounceMs = 0L)
        }
    }

    private fun applyChannels(
        rawList: List<Channel>,
        status: String,
        isLoading: Boolean,
        error: String?,
    ) {
        val numbered = rawList.mapIndexed { idx, ch -> NumberedChannel(idx + 1, ch) }
        val groupMap = LinkedHashMap<String, Int>()
        val langMap = LinkedHashMap<String, Int>()
        for (item in numbered) {
            val cat = item.channel.cat.ifBlank { "Live TV" }
            groupMap[cat] = (groupMap[cat] ?: 0) + 1
            val lang = formatLangLabel(item.channel.language)
            if (lang.isNotEmpty()) {
                langMap[lang] = (langMap[lang] ?: 0) + 1
            }
        }
        val groups = groupMap.entries
            .sortedBy { it.key.lowercase(Locale.US) }
            .map { GroupCount(it.key, it.value) }
        val langs = langMap.entries
            .sortedByDescending { it.value }
            .map { GroupCount(it.key, it.value) }

        _uiState.update { current ->
            val validCategory = if (current.selectedCategory == "All" || groupMap.containsKey(current.selectedCategory)) {
                current.selectedCategory
            } else {
                "All"
            }
            val validLang = if (current.selectedLanguage == "All" || langMap.containsKey(current.selectedLanguage)) {
                current.selectedLanguage
            } else {
                "All"
            }
            val next = current.copy(
                isLoading = isLoading,
                syncStatus = status,
                errorMessage = error,
                allChannels = numbered,
                groups = groups,
                languages = langs,
                selectedCategory = validCategory,
                selectedLanguage = validLang,
            )
            recomputeFiltered(next)
        }

        val currentInspected = _uiState.value.inspectedChannel
        val firstVisible = _uiState.value.filteredChannels.firstOrNull()
        if (currentInspected == null && firstVisible != null) {
            selectInspectedChannel(firstVisible, debounceMs = 100L)
        }
    }

    private fun recomputeFiltered(state: IptvUiState): IptvUiState {
        var pool = state.allChannels
        when (state.activeTab) {
            IptvTab.FAVORITES -> {
                pool = pool.filter { state.favoriteKeys.contains(it.channel.stableKey) }
            }
            IptvTab.RECENTS -> {
                val byKey = HashMap<String, NumberedChannel>(pool.size)
                for (item in pool) {
                    byKey[item.channel.stableKey] = item
                }
                pool = state.recentKeys.mapNotNull { byKey[it] }
            }
            IptvTab.HD -> {
                pool = pool.filter { isHdChannel(it.channel) }
                if (state.selectedCategory != "All") {
                    pool = pool.filter { it.channel.cat.ifBlank { "Live TV" } == state.selectedCategory }
                }
            }
            IptvTab.HOME, IptvTab.CHANNELS, IptvTab.TV_GUIDE -> {
                if (state.selectedCategory != "All") {
                    pool = pool.filter { it.channel.cat.ifBlank { "Live TV" } == state.selectedCategory }
                }
            }
        }

        if (state.selectedLanguage != "All") {
            pool = pool.filter { formatLangLabel(it.channel.language) == state.selectedLanguage }
        }

        val q = state.searchQuery.trim().lowercase(Locale.US)
        if (q.isNotEmpty()) {
            pool = pool.filter { item ->
                val ch = item.channel
                val epg = lookupEpg(ch, state.epgSummary)
                val epgText = if (epg != null) "${epg.title} ${epg.nextTitle}".lowercase(Locale.US) else ""
                ch.name.lowercase(Locale.US).contains(q) ||
                    ch.cat.lowercase(Locale.US).contains(q) ||
                    ch.language.lowercase(Locale.US).contains(q) ||
                    ch.id.lowercase(Locale.US).contains(q) ||
                    item.number.toString() == q ||
                    padChannelNumber(item.number) == q ||
                    epgText.contains(q)
            }
        }

        if (state.activeTab == IptvTab.TV_GUIDE) {
            pool = pool.sortedByDescending { if (lookupEpg(it.channel, state.epgSummary) != null) 1 else 0 }
        }

        val updatedInspected = if (state.inspectedChannel != null &&
            pool.any { it.channel.stableKey == state.inspectedChannel.channel.stableKey }
        ) {
            state.inspectedChannel
        } else {
            pool.firstOrNull()
        }

        return state.copy(
            filteredChannels = pool,
            inspectedChannel = updatedInspected,
        )
    }

    fun selectTab(tab: IptvTab) {
        _uiState.update { state ->
            val next = state.copy(
                activeTab = tab,
                selectedCategory = if (tab == IptvTab.FAVORITES || tab == IptvTab.RECENTS || tab == IptvTab.HOME || tab == IptvTab.HD) "All" else state.selectedCategory,
                selectedLanguage = if (tab == IptvTab.HOME || tab == IptvTab.HD) "All" else state.selectedLanguage,
            )
            recomputeFiltered(next)
        }
        _uiState.value.inspectedChannel?.let { selectInspectedChannel(it, debounceMs = 120L) }
    }

    fun selectCategory(category: String) {
        _uiState.update { state ->
            val nextTab = if (state.activeTab == IptvTab.FAVORITES || state.activeTab == IptvTab.RECENTS || state.activeTab == IptvTab.HOME) {
                IptvTab.CHANNELS
            } else {
                state.activeTab
            }
            recomputeFiltered(state.copy(activeTab = nextTab, selectedCategory = category))
        }
        _uiState.value.inspectedChannel?.let { selectInspectedChannel(it, debounceMs = 120L) }
    }

    fun selectLanguage(lang: String) {
        _uiState.update { state ->
            recomputeFiltered(state.copy(selectedLanguage = lang))
        }
    }

    fun setLiveByGenre(byGenre: Boolean) {
        _uiState.update { state ->
            val next = state.copy(
                liveByGenre = byGenre,
                selectedCategory = if (byGenre) state.selectedCategory else "All",
                selectedLanguage = if (!byGenre) state.selectedLanguage else "All",
            )
            recomputeFiltered(next)
        }
        _uiState.value.inspectedChannel?.let { selectInspectedChannel(it, debounceMs = 120L) }
    }

    fun toggleLangStrip() {
        _uiState.update { it.copy(isLangStripOpen = !it.isLangStripOpen) }
    }

    fun toggleSearch(open: Boolean) {
        _uiState.update { state ->
            val next = if (!open) {
                state.copy(isSearchOpen = false, searchQuery = "")
            } else {
                state.copy(isSearchOpen = true)
            }
            recomputeFiltered(next)
        }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { state ->
            recomputeFiltered(state.copy(searchQuery = query))
        }
    }

    fun resetFilters() {
        _uiState.update { state ->
            recomputeFiltered(
                state.copy(
                    activeTab = IptvTab.CHANNELS,
                    selectedCategory = "All",
                    selectedLanguage = "All",
                    searchQuery = "",
                    isSearchOpen = false,
                )
            )
        }
    }

    fun toggleFavorite(channel: Channel) {
        val key = channel.stableKey
        val nextFavs = LinkedHashSet(_uiState.value.favoriteKeys)
        val added = if (nextFavs.contains(key)) {
            nextFavs.remove(key)
            false
        } else {
            nextFavs.add(key)
            true
        }
        saveStringList(KEY_FAVORITES, nextFavs.toList())
        _uiState.update { state ->
            recomputeFiltered(state.copy(favoriteKeys = nextFavs))
        }
        showToast(if (added) "Added ${channel.name} to Favorites" else "Removed from Favorites")
    }

    fun recordRecent(channel: Channel) {
        val key = channel.stableKey
        val updated = listOf(key) + _uiState.value.recentKeys.filter { it != key }.take(23)
        saveStringList(KEY_RECENTS, updated)
        _uiState.update { state ->
            recomputeFiltered(state.copy(recentKeys = updated))
        }
    }

    fun selectInspectedChannel(item: NumberedChannel, debounceMs: Long = 180L) {
        val prev = _uiState.value.inspectedChannel
        val sameChannel = prev != null && prev.channel.stableKey == item.channel.stableKey
        _uiState.update { it.copy(inspectedChannel = item) }
        if (!sameChannel || _uiState.value.inspectorPrograms.isEmpty()) {
            loadInspectorSchedule(item, _uiState.value.inspectorDayOffset, debounceMs)
        }
    }

    fun setInspectorDayOffset(offset: Int) {
        _uiState.update { it.copy(inspectorDayOffset = offset) }
        _uiState.value.inspectedChannel?.let { ch ->
            loadInspectorSchedule(ch, offset, debounceMs = 0L)
        }
    }

    private fun loadInspectorSchedule(item: NumberedChannel, dayOffset: Int, debounceMs: Long) {
        inspectorJob?.cancel()
        inspectorJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            _uiState.update { it.copy(isInspectorEpgLoading = true) }
            val epgEntry = lookupEpg(item.channel, _uiState.value.epgSummary)
            val lookupId = epgEntry?.epgId?.ifBlank { item.channel.id } ?: item.channel.id
            val progs = runCatching {
                epgRepository.fetchChannelSchedulePrograms(
                    channelId = lookupId,
                    dayOffset = dayOffset,
                    channelName = item.channel.name,
                )
            }.getOrDefault(emptyList())
            _uiState.update { current ->
                if (current.inspectedChannel?.channel?.stableKey == item.channel.stableKey &&
                    current.inspectorDayOffset == dayOffset
                ) {
                    current.copy(inspectorPrograms = progs, isInspectorEpgLoading = false)
                } else {
                    current
                }
            }
        }
    }

    fun openEpgModal(item: NumberedChannel) {
        _uiState.update {
            it.copy(
                modalEpgChannel = item,
                modalDayOffset = 0,
                modalPrograms = emptyList(),
                isModalEpgLoading = true,
            )
        }
        loadModalSchedule(item, 0)
    }

    fun setModalDayOffset(offset: Int) {
        val ch = _uiState.value.modalEpgChannel ?: return
        _uiState.update { it.copy(modalDayOffset = offset, isModalEpgLoading = true) }
        loadModalSchedule(ch, offset)
    }

    fun closeEpgModal() {
        modalJob?.cancel()
        _uiState.update { it.copy(modalEpgChannel = null, isModalEpgLoading = false) }
    }

    fun retryModalEpg() {
        val ch = _uiState.value.modalEpgChannel ?: return
        viewModelScope.launch {
            refreshEpgSummary(forceRefresh = true)
            loadModalSchedule(ch, _uiState.value.modalDayOffset)
        }
    }

    private fun loadModalSchedule(item: NumberedChannel, dayOffset: Int) {
        modalJob?.cancel()
        modalJob = viewModelScope.launch {
            _uiState.update { it.copy(isModalEpgLoading = true) }
            val epgEntry = lookupEpg(item.channel, _uiState.value.epgSummary)
            val lookupId = epgEntry?.epgId?.ifBlank { item.channel.id } ?: item.channel.id
            val progs = runCatching {
                epgRepository.fetchChannelSchedulePrograms(
                    channelId = lookupId,
                    dayOffset = dayOffset,
                    channelName = item.channel.name,
                )
            }.getOrDefault(emptyList())
            _uiState.update { current ->
                if (current.modalEpgChannel?.channel?.stableKey == item.channel.stableKey &&
                    current.modalDayOffset == dayOffset
                ) {
                    current.copy(modalPrograms = progs, isModalEpgLoading = false)
                } else {
                    current
                }
            }
        }
    }

    fun checkForUpdate(forceRefresh: Boolean, userInitiated: Boolean) {
        viewModelScope.launch {
            if (userInitiated) {
                _uiState.update { it.copy(isCheckingUpdate = true) }
                showToast("Checking for PlusTV updates…")
            }
            val info = withContext(Dispatchers.IO) {
                appUpdateManager.checkForUpdate(forceRefresh = forceRefresh)
            }
            val shouldDialog = info.updateAvailable && (userInitiated || info.latestVersionCode != dismissedVersionCode)
            _uiState.update {
                it.copy(
                    updateInfo = info,
                    isCheckingUpdate = false,
                    showUpdateBanner = info.updateAvailable,
                    showUpdateDialog = shouldDialog,
                )
            }
            if (userInitiated && !info.updateAvailable) {
                val msg = if (info.source == "error") {
                    info.errorMessage.orEmpty().ifBlank { "Unable to check updates right now" }
                } else {
                    "PlusTV v${info.currentVersionName} is up to date"
                }
                showToast(msg)
            }
        }
    }

    fun openUpdateDialogOrCheck() {
        val current = _uiState.value.updateInfo
        if (current != null && current.updateAvailable) {
            _uiState.update { it.copy(showUpdateDialog = true) }
        } else {
            checkForUpdate(forceRefresh = true, userInitiated = true)
        }
    }

    fun dismissUpdateDialog() {
        val ver = _uiState.value.updateInfo?.latestVersionCode ?: -1
        if (ver > 0) dismissedVersionCode = ver
        _uiState.update { it.copy(showUpdateDialog = false) }
    }

    fun dismissUpdateBanner() {
        _uiState.update { it.copy(showUpdateBanner = false) }
    }

    fun showToast(message: String) {
        toastJob?.cancel()
        _uiState.update { it.copy(toastMessage = message) }
        toastJob = viewModelScope.launch {
            delay(2300L)
            _uiState.update { it.copy(toastMessage = null) }
        }
    }

    fun handleBackPress(): Boolean {
        val s = _uiState.value
        if (s.modalEpgChannel != null) {
            closeEpgModal()
            return true
        }
        if (s.isSearchOpen || s.searchQuery.isNotBlank()) {
            toggleSearch(false)
            return true
        }
        if (s.activeTab != IptvTab.HOME) {
            selectTab(IptvTab.HOME)
            return true
        }
        if (s.selectedCategory != "All" || s.selectedLanguage != "All") {
            resetFilters()
            return true
        }
        return false
    }

    private fun readStringList(key: String): List<String> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val list = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val v = arr.optString(i, "").orEmpty().trim()
                if (v.isNotEmpty()) list.add(v)
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun saveStringList(key: String, values: List<String>) {
        val arr = JSONArray()
        values.forEach { arr.put(it) }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "plustv_iptv_prefs"
        private const val KEY_FAVORITES = "favorites_v1"
        private const val KEY_RECENTS = "recents_v1"
        private const val AUTO_SYNC_INTERVAL_MS = 15L * 60L * 1000L

        fun padChannelNumber(n: Int): String = when {
            n < 10 -> "00$n"
            n < 100 -> "0$n"
            else -> n.toString()
        }

        fun formatLangLabel(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            return trimmed.substring(0, 1).uppercase(Locale.US) + trimmed.substring(1).lowercase(Locale.US)
        }

        private val hdRegex = Regex("\\b(hd|fhd|uhd|4k|1080p?|720p?)\\b", RegexOption.IGNORE_CASE)

        fun isHdChannel(channel: Channel): Boolean =
            hdRegex.containsMatchIn(channel.name) || hdRegex.containsMatchIn(channel.cat)

        fun lookupEpg(channel: Channel, summary: Map<String, EpgNowNext>): EpgNowNext? {
            if (summary.isEmpty()) return null
            if (channel.id.isNotBlank()) {
                summary[channel.id]?.let { return it }
            }
            val norm = normalizeName(channel.name)
            if (norm.isNotEmpty()) {
                summary["name:$norm"]?.let { return it }
            }
            val base = normalizeBaseName(channel.name)
            if (base.isNotEmpty()) {
                summary["name:$base"]?.let { return it }
            }
            return null
        }

        fun calcProgressFraction(startMs: Long, endMs: Long): Float {
            if (startMs <= 0L || endMs <= startMs) return 0.35f
            val now = System.currentTimeMillis()
            if (now in startMs..endMs) {
                return ((now - startMs).toFloat() / (endMs - startMs).toFloat()).coerceIn(0.06f, 0.98f)
            }
            val cal = Calendar.getInstance()
            cal.timeInMillis = now
            val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            cal.timeInMillis = startMs
            val sMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            cal.timeInMillis = endMs
            var eMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            if (eMin <= sMin) eMin += 1440
            var probe = nowMin
            if (probe < sMin && eMin > 1440) probe += 1440
            if (probe in sMin..eMin) {
                return ((probe - sMin).toFloat() / (eMin - sMin).toFloat()).coerceIn(0.06f, 0.98f)
            }
            return 0.35f
        }

        private fun normalizeName(name: String): String =
            name.lowercase(Locale.US)
                .replace("&", "and")
                .replace(Regex("[^a-z0-9]+"), "")
                .trim()

        private fun normalizeBaseName(name: String): String =
            name.lowercase(Locale.US)
                .replace("&", "and")
                .replace(Regex("\\b(hd|sd|fhd|uhd|4k|plus|tv)\\b"), " ")
                .replace(Regex("[^a-z0-9]+"), "")
                .trim()
    }
}
