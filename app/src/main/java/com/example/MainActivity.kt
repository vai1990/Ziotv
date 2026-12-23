package com.example

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.iptv.IptvPortalScreen
import com.example.iptv.IptvViewModel
import com.example.server.LocalServerState
import com.example.stream.Channel
import com.example.stream.LegacyTlsHelper
import com.example.ui.theme.PlusTvTheme

class MainActivity : ComponentActivity() {

    private val viewModel: IptvViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        LegacyTlsHelper.init(this)
        window.setBackgroundDrawable(ColorDrawable(AndroidColor.parseColor("#07080A")))

        // Apply edge-to-edge on Android 6.0+ (API 23+); avoid Fire OS 5 / API 22 TV DecorView issues
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
                    navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
                )
            }
        }

        setContent {
            PlusTvTheme {
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                val serverState by LocalServerState.state.collectAsStateWithLifecycle()

                BackHandler(enabled = true) {
                    if (!viewModel.handleBackPress()) {
                        finish()
                    }
                }

                IptvPortalScreen(
                    state = state,
                    isServerRunning = serverState.isRunning,
                    onPlayChannel = { channel -> launchPlayer(channel) },
                    onOpenServer = {
                        startActivity(Intent(this@MainActivity, ServerActivity::class.java))
                    },
                    onSelectTab = viewModel::selectTab,
                    onSelectCategory = viewModel::selectCategory,
                    onSelectLanguage = viewModel::selectLanguage,
                    onToggleLangStrip = viewModel::toggleLangStrip,
                    onSetLiveByGenre = viewModel::setLiveByGenre,
                    onToggleSearch = viewModel::toggleSearch,
                    onSearchQueryChange = viewModel::setSearchQuery,
                    onToggleFavorite = viewModel::toggleFavorite,
                    onFocusChannel = { item -> viewModel.selectInspectedChannel(item) },
                    onSelectInspectorDayOffset = viewModel::setInspectorDayOffset,
                    onOpenEpgModal = viewModel::openEpgModal,
                    onSelectModalDayOffset = viewModel::setModalDayOffset,
                    onCloseEpgModal = viewModel::closeEpgModal,
                    onRetryModalEpg = viewModel::retryModalEpg,
                    onResetFilters = viewModel::resetFilters,
                    onRefresh = { viewModel.refreshAll(userInitiated = true) },
                    onCheckUpdate = viewModel::openUpdateDialogOrCheck,
                    onDownloadUpdate = { url -> viewModel.appUpdateManager.openUpdateDownload(url) },
                    onDismissUpdateBanner = viewModel::dismissUpdateBanner,
                    onViewReleaseNotes = { url -> viewModel.appUpdateManager.openReleasePage(url) },
                    onDismissUpdateDialog = viewModel::dismissUpdateDialog,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.onAppResumed()
    }

    private fun launchPlayer(channel: Channel) {
        viewModel.recordRecent(channel)
        val intent = channel.toIntentExtras(Intent(this, NativePlayerActivity::class.java))
        startActivity(intent)
    }
}
