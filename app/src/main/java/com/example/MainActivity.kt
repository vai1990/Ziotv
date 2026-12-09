package com.example

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.server.LocalServerState
import com.example.stream.Channel
import com.example.stream.ChannelRepository
import com.example.stream.EpgRepository
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PlusTvTheme
import com.example.update.AppUpdateInfo
import com.example.update.AppUpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private lateinit var channelRepository: ChannelRepository
    private lateinit var epgRepository: EpgRepository
    private lateinit var appUpdateManager: AppUpdateManager

    @Volatile
    private var activeWebView: WebView? = null
    @Volatile
    private var lastNativeChannelsJson: String = ""
    @Volatile
    private var lastNativeErrorDetail: String = ""
    @Volatile
    private var lastEpgSummaryJson: String = "{}"
    @Volatile
    private var lastChannelEpgJson: String = "{}"
    @Volatile
    private var lastUpdateInfoJson: String = "{}"

    private val updateInfoState = MutableStateFlow<AppUpdateInfo?>(null)
    private val showUpdateDialogState = MutableStateFlow(false)
    private var dismissedVersionCode: Int = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        channelRepository = ChannelRepository(this)
        epgRepository = EpgRepository(this)
        appUpdateManager = AppUpdateManager(this)

        runCatching {
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            )
        }

        // Automatically check GitHub Releases for a newer PlusTV APK on startup
        triggerUpdateCheck(forceRefresh = false, userInitiated = false)

        setContent {
            PlusTvTheme {
                val updateInfo by updateInfoState.collectAsStateWithLifecycle()
                val showDialog by showUpdateDialogState.collectAsStateWithLifecycle()

                PortalWebViewScreen(
                    webAppInterface = remember { WebAppInterface() },
                    onWebViewBound = { activeWebView = it },
                    onExitRequested = { finish() },
                )

                val availableInfo = updateInfo
                if (showDialog && availableInfo != null && availableInfo.updateAvailable) {
                    AppUpdateDialog(
                        info = availableInfo,
                        onUpdateNow = {
                            showUpdateDialogState.value = false
                            appUpdateManager.openUpdateDownload(availableInfo.apkUrl)
                        },
                        onViewReleaseNotes = {
                            appUpdateManager.openReleasePage(availableInfo.releasePageUrl)
                        },
                        onDismiss = {
                            dismissedVersionCode = availableInfo.latestVersionCode
                            showUpdateDialogState.value = false
                        },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        activeWebView?.evaluateJavascript(
            "window.onAppResumed && window.onAppResumed();",
            null,
        )
    }

    private fun triggerUpdateCheck(forceRefresh: Boolean, userInitiated: Boolean) {
        lifecycleScope.launch(Dispatchers.IO) {
            val info = appUpdateManager.checkForUpdate(forceRefresh = forceRefresh)
            lastUpdateInfoJson = info.toJsonString()
            updateInfoState.value = info
            if (info.updateAvailable && (userInitiated || info.latestVersionCode != dismissedVersionCode)) {
                showUpdateDialogState.value = true
            }
            val initiatedJs = if (userInitiated) "true" else "false"
            withContext(Dispatchers.Main) {
                activeWebView?.evaluateJavascript(
                    "window.onAppUpdateChecked && window.onAppUpdateChecked($initiatedJs);",
                    null,
                )
            }
        }
    }

    /**
     * JavaScript bridge exposed to assets/index.html as window.AndroidPortal
     */
    inner class WebAppInterface {

        @JavascriptInterface
        fun launchNativeWithHeaders(
            url: String?,
            name: String?,
            channelId: String?,
            keyId: String?,
            key: String?,
            keyUrl: String?,
            logo: String?,
            cat: String?,
            licenseUrl: String?,
            cookie: String?,
            userAgent: String?,
            referer: String?,
            origin: String?,
        ) {
            val channel = Channel(
                id = channelId.orEmpty().trim(),
                name = name.orEmpty().trim().ifBlank { "Live Channel" },
                logo = logo.orEmpty().trim(),
                cat = cat.orEmpty().trim().ifBlank { "Live TV" },
                url = url.orEmpty().trim(),
                keyId = keyId.orEmpty().trim(),
                key = key.orEmpty().trim(),
                keyUrl = keyUrl.orEmpty().trim(),
                licenseUrl = licenseUrl.orEmpty().trim(),
                cookie = cookie.orEmpty().trim(),
                userAgent = userAgent.orEmpty().trim(),
                referer = referer.orEmpty().trim(),
                origin = origin.orEmpty().trim(),
            )
            runOnUiThread {
                val intent = channel.toIntentExtras(Intent(this@MainActivity, NativePlayerActivity::class.java))
                startActivity(intent)
            }
        }

        @JavascriptInterface
        fun launchNative(
            url: String?,
            name: String?,
            channelId: String?,
            keyId: String?,
            key: String?,
            keyUrl: String?,
            logo: String?,
            cat: String?,
            licenseUrl: String?,
        ) {
            launchNativeWithHeaders(
                url = url,
                name = name,
                channelId = channelId,
                keyId = keyId,
                key = key,
                keyUrl = keyUrl,
                logo = logo,
                cat = cat,
                licenseUrl = licenseUrl,
                cookie = "",
                userAgent = "",
                referer = "",
                origin = "",
            )
        }

        @JavascriptInterface
        fun fetchChannelsSync(): String {
            return channelRepository.fetchRawJsonSync().orEmpty()
        }

        @JavascriptInterface
        fun getCachedChannelsSync(): String {
            val (raw, _) = channelRepository.getCachedOrSeedRawJson()
            return raw.orEmpty()
        }

        @JavascriptInterface
        fun getLastNativeChannelsJson(): String {
            return lastNativeChannelsJson
        }

        @JavascriptInterface
        fun getLastNativeErrorDetail(): String {
            return lastNativeErrorDetail
        }

        @JavascriptInterface
        fun requestChannelsAsync(forceRefresh: Boolean) {
            lifecycleScope.launch(Dispatchers.IO) {
                val result = channelRepository.fetchRawJsonWithSource()
                lastNativeChannelsJson = result.rawJson.orEmpty()
                lastNativeErrorDetail = result.errorDetail.orEmpty()
                val safeSource = result.source.replace("'", "")
                val forceJs = if (forceRefresh) "true" else "false"
                withContext(Dispatchers.Main) {
                    activeWebView?.evaluateJavascript(
                        "window.onNativeChannelsLoaded && window.onNativeChannelsLoaded('$safeSource', $forceJs);",
                        null,
                    )
                }
            }
        }

        @JavascriptInterface
        fun requestEpgSummaryAsync(forceRefresh: Boolean) {
            lifecycleScope.launch(Dispatchers.IO) {
                val summary = runCatching {
                    epgRepository.buildNowNextSummaryJson(forceRefresh)
                }.getOrDefault("{}")
                lastEpgSummaryJson = summary
                withContext(Dispatchers.Main) {
                    activeWebView?.evaluateJavascript(
                        "window.onEpgSummaryLoaded && window.onEpgSummaryLoaded();",
                        null,
                    )
                }
            }
        }

        @JavascriptInterface
        fun getLastEpgSummaryJson(): String {
            return lastEpgSummaryJson
        }

        @JavascriptInterface
        fun requestChannelEpgAsync(channelId: String?, dayOffset: Int) {
            requestChannelEpgByKeyAsync(channelId, "", channelId, dayOffset)
        }

        @JavascriptInterface
        fun requestChannelEpgByKeyAsync(
            channelId: String?,
            channelName: String?,
            requestKey: String?,
            dayOffset: Int,
        ) {
            val cleanId = channelId.orEmpty().trim()
            val cleanName = channelName.orEmpty().trim()
            val cleanKey = requestKey.orEmpty().trim().ifEmpty { cleanId.ifEmpty { cleanName } }
            lifecycleScope.launch(Dispatchers.IO) {
                val scheduleJson = runCatching {
                    epgRepository.fetchChannelScheduleJson(
                        channelId = cleanId,
                        dayOffset = dayOffset,
                        channelName = cleanName,
                    )
                }.getOrDefault("{\"ok\":false,\"programs\":[]}")
                lastChannelEpgJson = scheduleJson
                val escapedKey = cleanKey.replace("\\", "\\\\").replace("'", "\\'")
                withContext(Dispatchers.Main) {
                    activeWebView?.evaluateJavascript(
                        "window.onChannelEpgLoaded && window.onChannelEpgLoaded('$escapedKey', $dayOffset);",
                        null,
                    )
                }
            }
        }

        @JavascriptInterface
        fun getLastChannelEpgJson(): String {
            return lastChannelEpgJson
        }

        @JavascriptInterface
        fun getAppVersionName(): String {
            return BuildConfig.VERSION_NAME
        }

        @JavascriptInterface
        fun getAppVersionCode(): Int {
            return BuildConfig.VERSION_CODE
        }

        @JavascriptInterface
        fun checkForUpdateAsync(forceRefresh: Boolean, userInitiated: Boolean) {
            triggerUpdateCheck(forceRefresh = forceRefresh, userInitiated = userInitiated)
        }

        @JavascriptInterface
        fun getLastUpdateInfoJson(): String {
            return if (lastUpdateInfoJson.length > 2) {
                lastUpdateInfoJson
            } else {
                appUpdateManager.getLastCachedInfo().toJsonString()
            }
        }

        @JavascriptInterface
        fun triggerAppUpdateDownload(url: String?) {
            runOnUiThread {
                appUpdateManager.openUpdateDownload(url)
            }
        }

        @JavascriptInterface
        fun openUpdateDialog() {
            val current = updateInfoState.value
            if (current != null && current.updateAvailable) {
                showUpdateDialogState.value = true
            } else {
                triggerUpdateCheck(forceRefresh = true, userInitiated = true)
            }
        }

        @JavascriptInterface
        fun openServer() {
            runOnUiThread {
                startActivity(Intent(this@MainActivity, ServerActivity::class.java))
            }
        }

        @JavascriptInterface
        fun isServerRunning(): Boolean {
            return LocalServerState.state.value.isRunning
        }
    }
}

@Composable
private fun AppUpdateDialog(
    info: AppUpdateInfo,
    onUpdateNow: () -> Unit,
    onViewReleaseNotes: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sizeText = AppUpdateInfo.formatSize(info.apkSizeBytes)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("app_update_dialog"),
        containerColor = MaterialTheme.colorScheme.surface,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        icon = {
            Icon(
                imageVector = Icons.Rounded.SystemUpdate,
                contentDescription = stringResource(R.string.update_dialog_title),
                tint = MaterialTheme.colorScheme.primary,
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
                    color = MaterialTheme.colorScheme.surfaceVariant,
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
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Bold,
                        )
                        if (sizeText.isNotEmpty()) {
                            Text(
                                text = sizeText,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
                if (info.releaseNotes.isNotBlank()) {
                    Text(
                        text = info.releaseNotes,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = stringResource(R.string.update_install_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onUpdateNow,
                modifier = Modifier.testTag("update_now_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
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
                    Text(stringResource(R.string.update_release_page))
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("update_later_button"),
                ) {
                    Text(stringResource(R.string.update_later))
                }
            }
        },
    )
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PortalWebViewScreen(
    webAppInterface: MainActivity.WebAppInterface,
    onWebViewBound: (WebView?) -> Unit,
    onExitRequested: () -> Unit,
) {
    val density = LocalDensity.current
    val statusBarDp = with(density) { WindowInsets.statusBars.getTop(this).toDp().value }
    val navBarDp = with(density) { WindowInsets.navigationBars.getBottom(this).toDp().value }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var isPageReady by remember { mutableStateOf(false) }
    val serverState by LocalServerState.state.collectAsStateWithLifecycle()

    LaunchedEffect(isPageReady, statusBarDp, navBarDp) {
        if (isPageReady) {
            webViewRef?.evaluateJavascript(
                "window.applySafeAreaInsets && window.applySafeAreaInsets(${statusBarDp.toInt()}, ${navBarDp.toInt()});",
                null,
            )
        }
    }

    LaunchedEffect(isPageReady, serverState.isRunning, serverState.vlcPlaylistUrl) {
        if (isPageReady) {
            val runningJs = if (serverState.isRunning) "true" else "false"
            val escapedUrl = serverState.vlcPlaylistUrl.replace("'", "\\'")
            webViewRef?.evaluateJavascript(
                "window.updateServerStatus && window.updateServerStatus($runningJs, '$escapedUrl');",
                null,
            )
        }
    }

    BackHandler(enabled = true) {
        val wv = webViewRef
        if (wv != null) {
            wv.evaluateJavascript("window.handleAndroidBack ? window.handleAndroidBack() : false;") { result ->
                if (result != "true") {
                    if (wv.canGoBack()) {
                        wv.goBack()
                    } else {
                        onExitRequested()
                    }
                }
            }
        } else {
            onExitRequested()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            onWebViewBound(null)
            webViewRef?.apply {
                removeJavascriptInterface("AndroidPortal")
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .testTag("portal_webview_container"),
    ) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .testTag("portal_webview"),
            factory = { context ->
                WebView(context).apply {
                    setBackgroundColor(AndroidColor.parseColor("#0C0F1A"))
                    overScrollMode = WebView.OVER_SCROLL_NEVER
                    isFocusable = true
                    isFocusableInTouchMode = true
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        allowFileAccess = true
                        @Suppress("DEPRECATION")
                        allowFileAccessFromFileURLs = true
                        @Suppress("DEPRECATION")
                        allowUniversalAccessFromFileURLs = true
                        loadsImagesAutomatically = true
                        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        cacheMode = WebSettings.LOAD_DEFAULT
                        mediaPlaybackRequiresUserGesture = false
                    }
                    addJavascriptInterface(webAppInterface, "AndroidPortal")
                    webChromeClient = WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): Boolean {
                            val scheme = request?.url?.scheme.orEmpty()
                            return scheme != "file" && scheme != "https" && scheme != "http"
                        }

                        @Suppress("DEPRECATION")
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            url: String?,
                        ): Boolean {
                            val lower = url.orEmpty().lowercase()
                            return !lower.startsWith("file:") &&
                                !lower.startsWith("https:") &&
                                !lower.startsWith("http:")
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            isPageReady = true
                            view?.requestFocus()
                            view?.evaluateJavascript(
                                "window.applySafeAreaInsets && window.applySafeAreaInsets(${statusBarDp.toInt()}, ${navBarDp.toInt()});",
                                null,
                            )
                            view?.evaluateJavascript(
                                "window.onAppUpdateChecked && window.onAppUpdateChecked(false);",
                                null,
                            )
                        }
                    }
                    loadUrl("file:///android_asset/index.html")
                    requestFocus()
                    webViewRef = this
                    onWebViewBound(this)
                }
            },
        )

        if (!isPageReady) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ObsidianBg),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

