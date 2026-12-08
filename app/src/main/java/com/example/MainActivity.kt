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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.server.LocalServerState
import com.example.stream.Channel
import com.example.stream.ChannelRepository
import com.example.stream.EpgRepository
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.PlusTvTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private lateinit var channelRepository: ChannelRepository
    private lateinit var epgRepository: EpgRepository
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        channelRepository = ChannelRepository(this)
        epgRepository = EpgRepository(this)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )

        setContent {
            PlusTvTheme {
                PortalWebViewScreen(
                    webAppInterface = remember { WebAppInterface() },
                    onWebViewBound = { activeWebView = it },
                    onExitRequested = { finish() },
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
            val cleanId = channelId.orEmpty().trim()
            lifecycleScope.launch(Dispatchers.IO) {
                val scheduleJson = runCatching {
                    epgRepository.fetchChannelScheduleJson(cleanId, dayOffset)
                }.getOrDefault("{\"ok\":false,\"programs\":[]}")
                lastChannelEpgJson = scheduleJson
                val escapedId = cleanId.replace("'", "\\'")
                withContext(Dispatchers.Main) {
                    activeWebView?.evaluateJavascript(
                        "window.onChannelEpgLoaded && window.onChannelEpgLoaded('$escapedId', $dayOffset);",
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

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            isPageReady = true
                            view?.evaluateJavascript(
                                "window.applySafeAreaInsets && window.applySafeAreaInsets(${statusBarDp.toInt()}, ${navBarDp.toInt()});",
                                null,
                            )
                        }
                    }
                    loadUrl("file:///android_asset/index.html")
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
