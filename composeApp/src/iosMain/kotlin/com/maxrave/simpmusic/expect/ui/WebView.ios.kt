package com.maxrave.simpmusic.expect.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.readValue
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSDate
import platform.Foundation.NSError
import platform.Foundation.NSHTTPCookie
import platform.Foundation.NSHTTPCookieStorage
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.distantPast
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKUIDelegateProtocol
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebsiteDataStore
import platform.WebKit.WKWindowFeatures
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

/**
 * Mobile Safari UA (without WKWebView tokens) so Google ServiceLogin and Spotify accounts
 * accept embedded sign-in cleanly without returning 403 disallowed_useragent.
 */
internal const val IOS_SAFARI_LOGIN_UA =
    "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"

internal data class CachedIosCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String,
    val isSecure: Boolean,
)

/**
 * Synchronous in-memory mirror of `WKHTTPCookieStore` refreshed on every navigation commit/finish
 * BEFORE invoking `onPageFinished(url)`. Avoids main-thread deadlocks while exposing HTTPOnly
 * auth cookies (`SAPISID`, `__Secure-3PAPISID`, `SID`, `sp_dc`) to `WebViewCookieManager.getCookie`.
 */
internal object IosWebViewCookieCache {
    private var snapshot: List<CachedIosCookie> = emptyList()

    fun updateFromNsCookies(cookies: List<*>?) {
        val merged = mutableListOf<Any?>()
        if (cookies != null) merged.addAll(cookies)
        NSHTTPCookieStorage.sharedHTTPCookieStorage.cookies?.let { shared ->
            merged.addAll(shared)
        }
        val parsed =
            merged.mapNotNull { raw ->
                val c = raw as? NSHTTPCookie ?: return@mapNotNull null
                val name = c.name
                val value = c.value
                if (name.isEmpty()) return@mapNotNull null
                CachedIosCookie(
                    name = name,
                    value = value,
                    domain = c.domain.lowercase(),
                    path = c.path.ifEmpty { "/" },
                    isSecure = c.isSecure(),
                )
            }
        snapshot = parsed
    }

    fun hasCookieNamed(name: String): Boolean = snapshot.any { it.name == name && it.value.isNotBlank() }

    fun clear() {
        snapshot = emptyList()
    }

    fun cookieHeaderFor(url: String): String {
        val nsUrl = NSURL.URLWithString(url) ?: return ""
        val host = nsUrl.host?.lowercase() ?: return ""
        val reqPath = nsUrl.path?.ifEmpty { "/" } ?: "/"
        val isHttps = nsUrl.scheme?.lowercase() == "https"

        // Deduplicate by cookie name, preferring more specific domain + path matches.
        val matched = linkedMapOf<String, CachedIosCookie>()
        for (c in snapshot) {
            if (c.isSecure && !isHttps) continue
            val cleanDomain = c.domain.trimStart('.')
            val domainMatches = host == cleanDomain || host.endsWith(".$cleanDomain")
            if (!domainMatches) continue
            val pathMatches = reqPath == c.path || reqPath.startsWith(c.path)
            if (!pathMatches) continue

            val existing = matched[c.name]
            if (existing == null || c.domain.length >= existing.domain.length) {
                matched[c.name] = c
            }
        }
        return matched.values.joinToString("; ") { "${it.name}=${it.value}" }
    }

    fun count(): Int = snapshot.size
}

actual fun createWebViewCookieManager(): WebViewCookieManager =
    object : WebViewCookieManager {
        override fun getCookie(url: String): String = IosWebViewCookieCache.cookieHeaderFor(url)

        override fun removeAllCookies() {
            IosWebViewCookieCache.clear()
            val store = WKWebsiteDataStore.defaultDataStore()
            store.removeDataOfTypes(
                dataTypes = WKWebsiteDataStore.allWebsiteDataTypes(),
                modifiedSince = NSDate.distantPast,
            ) {}
            val shared = NSHTTPCookieStorage.sharedHTTPCookieStorage
            shared.cookies?.forEach { raw ->
                (raw as? NSHTTPCookie)?.let { shared.deleteCookie(it) }
            }
        }
    }

@OptIn(ExperimentalForeignApi::class)
private class IosLoginWebViewDelegate(
    private val state: MutableState<WebViewState>,
    private val getOnPageFinished: () -> ((String) -> Unit),
    private val getOnDiscordToken: (() -> ((String) -> Unit))? = null,
) : NSObject(),
    WKNavigationDelegateProtocol,
    WKUIDelegateProtocol {
    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        didStartProvisionalNavigation: WKNavigation?,
    ) {
        state.value = WebViewState.Loading(25)
    }

    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        didCommitNavigation: WKNavigation?,
    ) {
        state.value = WebViewState.Loading(65)
        syncCookiesAndNotify(webView, triggerCallback = false)
    }

    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        didFinishNavigation: WKNavigation?,
    ) {
        syncCookiesAndNotify(webView, triggerCallback = true)
    }

    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        didFailNavigation: WKNavigation?,
        withError: NSError,
    ) {
        if (withError.code != -999L) {
            println("SimpMusic iOS WebView: navigation error ${withError.code}: ${withError.localizedDescription}")
        }
        state.value = WebViewState.Finished
    }

    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        didFailProvisionalNavigation: WKNavigation?,
        withError: NSError,
    ) {
        if (withError.code != -999L) {
            println("SimpMusic iOS WebView: provisional error ${withError.code}: ${withError.localizedDescription}")
        }
        state.value = WebViewState.Finished
    }

    override fun webView(
        webView: WKWebView,
        createWebViewWithConfiguration: WKWebViewConfiguration,
        forNavigationAction: WKNavigationAction,
        windowFeatures: WKWindowFeatures,
    ): WKWebView? {
        // Load target="_blank" OAuth/2FA popups inside the same WebView instead of dropping them.
        if (forNavigationAction.targetFrame == null) {
            webView.loadRequest(forNavigationAction.request)
        }
        return null
    }

    private fun syncCookiesAndNotify(
        webView: WKWebView,
        triggerCallback: Boolean,
        retryAttempt: Int = 0,
    ) {
        val currentUrl = webView.URL?.absoluteString.orEmpty()
        webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { cookies ->
            IosWebViewCookieCache.updateFromNsCookies(cookies)
            if (triggerCallback) {
                state.value = WebViewState.Finished
                if (currentUrl.isNotEmpty()) {
                    getOnPageFinished().invoke(currentUrl)
                }
                // WebKit occasionally flushes HTTPOnly `sp_dc` cookies asynchronously a few hundred ms
                // after accounts.spotify.com/.../status finishes loading. Retry briefly until `sp_dc`
                // arrives so Spotify Web Login never misses the session cookie.
                val isSpotifyPostAuth =
                    currentUrl.contains("accounts.spotify.com", ignoreCase = true) &&
                        currentUrl.contains("/status", ignoreCase = true) ||
                        currentUrl.startsWith("https://open.spotify.com/", ignoreCase = true)
                if (isSpotifyPostAuth && !IosWebViewCookieCache.hasCookieNamed("sp_dc") && retryAttempt < 3) {
                    val delayMs =
                        when (retryAttempt) {
                            0 -> 400L
                            1 -> 1200L
                            else -> 2500L
                        }
                    val targetUrl = currentUrl
                    dispatch_after(
                        dispatch_time(DISPATCH_TIME_NOW, delayMs * NSEC_PER_MSEC.toLong()),
                        dispatch_get_main_queue(),
                    ) {
                        if (webView.navigationDelegate != null && webView.URL?.absoluteString == targetUrl) {
                            syncCookiesAndNotify(webView, triggerCallback = true, retryAttempt = retryAttempt + 1)
                        }
                    }
                }
                val discordCb = getOnDiscordToken?.invoke()
                if (discordCb != null && currentUrl.contains("discord.com/channels")) {
                    webView.evaluateJavaScript(
                        "(function(){try{var f=document.createElement('iframe');document.body.appendChild(f);var t=f.contentWindow.localStorage.token;f.remove();return t?t.replace(/\"/g,''):'';}catch(e){return '';}})()",
                    ) { result, _ ->
                        val token = result as? String
                        if (!token.isNullOrBlank()) {
                            discordCb(token)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun PlatformWebView(
    state: MutableState<WebViewState>,
    initUrl: String,
    aboveContent: @Composable (BoxScope.() -> Unit),
    clearCookies: Boolean,
    onPageFinished: (String) -> Unit,
) {
    val latestOnPageFinished by rememberUpdatedState(onPageFinished)
    // Hold a strong reference to the ObjC delegate (WKWebView keeps only a weak ref).
    val delegate =
        remember(state) {
            IosLoginWebViewDelegate(
                state = state,
                getOnPageFinished = { latestOnPageFinished },
            )
        }
    val webViewHolder = remember { arrayOfNulls<WKWebView>(1) }

    DisposableEffect(Unit) {
        onDispose {
            webViewHolder[0]?.apply {
                stopLoading()
                navigationDelegate = null
                UIDelegate = null
            }
            webViewHolder[0] = null
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        UIKitView(
            modifier = Modifier.fillMaxSize(),
            factory = {
                val config =
                    WKWebViewConfiguration().apply {
                        websiteDataStore = WKWebsiteDataStore.defaultDataStore()
                        allowsInlineMediaPlayback = true
                        defaultWebpagePreferences.allowsContentJavaScript = true
                    }
                val wv =
                    WKWebView(
                        frame = CGRectZero.readValue(),
                        configuration = config,
                    ).apply {
                        customUserAgent = IOS_SAFARI_LOGIN_UA
                        allowsBackForwardNavigationGestures = true
                        navigationDelegate = delegate
                        UIDelegate = delegate
                    }
                webViewHolder[0] = wv

                val loadInitial = {
                    val nsUrl = NSURL.URLWithString(initUrl)
                    if (nsUrl != null) {
                        wv.loadRequest(NSURLRequest.requestWithURL(nsUrl))
                    }
                }

                if (clearCookies) {
                    IosWebViewCookieCache.clear()
                    val store = config.websiteDataStore
                    store.removeDataOfTypes(
                        dataTypes = WKWebsiteDataStore.allWebsiteDataTypes(),
                        modifiedSince = NSDate.distantPast,
                    ) {
                        loadInitial()
                    }
                } else {
                    loadInitial()
                }
                wv
            },
        )
        if (state.value is WebViewState.Loading) {
            LinearProgressIndicator(
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
        aboveContent()
    }
}

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun DiscordWebView(
    state: MutableState<WebViewState>,
    aboveContent: @Composable (BoxScope.() -> Unit),
    onLoginDone: (token: String) -> Unit,
) {
    val latestOnLoginDone by rememberUpdatedState(onLoginDone)
    val delegate =
        remember(state) {
            IosLoginWebViewDelegate(
                state = state,
                getOnPageFinished = { {} },
                getOnDiscordToken = { latestOnLoginDone },
            )
        }
    val webViewHolder = remember { arrayOfNulls<WKWebView>(1) }

    DisposableEffect(Unit) {
        onDispose {
            webViewHolder[0]?.apply {
                stopLoading()
                navigationDelegate = null
                UIDelegate = null
            }
            webViewHolder[0] = null
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        UIKitView(
            modifier = Modifier.fillMaxSize(),
            factory = {
                val config =
                    WKWebViewConfiguration().apply {
                        websiteDataStore = WKWebsiteDataStore.defaultDataStore()
                        defaultWebpagePreferences.allowsContentJavaScript = true
                    }
                val wv =
                    WKWebView(
                        frame = CGRectZero.readValue(),
                        configuration = config,
                    ).apply {
                        customUserAgent = IOS_SAFARI_LOGIN_UA
                        navigationDelegate = delegate
                        UIDelegate = delegate
                    }
                webViewHolder[0] = wv
                NSURL.URLWithString("https://discord.com/login")?.let { nsUrl ->
                    wv.loadRequest(NSURLRequest.requestWithURL(nsUrl))
                }
                wv
            },
        )
        if (state.value is WebViewState.Loading) {
            LinearProgressIndicator(
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
        aboveContent()
    }
}
