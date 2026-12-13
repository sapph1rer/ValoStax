package app.valostax

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.res.stringResource

/** Riot's own web login; on success it redirects to playvalorant.com with the tokens in the URL fragment. */
private const val AUTH_URL = "https://auth.riotgames.com/authorize" +
    "?redirect_uri=https%3A%2F%2Fplayvalorant.com%2Fopt_in&client_id=play-valorant-web-prod" +
    "&response_type=token%20id_token&nonce=1&scope=account%20openid"

/** Signs out everywhere the app keeps a trace of the account. */
fun logout(ctx: android.content.Context) {
    runCatching { Core.logout() }
    CookieManager.getInstance().apply { removeAllCookies(null); removeSessionCookies(null); flush() }
    android.webkit.WebStorage.getInstance().deleteAllData()
    android.webkit.WebViewDatabase.getInstance(ctx).clearHttpAuthUsernamePassword()
    runCatching { WebView(ctx).apply { clearCache(true); clearHistory(); clearFormData(); destroy() } }
    // No background logins and no alerts for an account that signed out.
    Notifier.schedule(ctx, false)
    ctx.getSystemService(android.app.NotificationManager::class.java).cancelAll()
    Prefs(ctx).apply { putStr("told.daily", ""); putStr("told.wish", ""); putStr("told.night", "") }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun LoginScreen(onTokens: (access: String, id: String) -> Unit) {
    var loading by remember { mutableStateOf(true) }
    var web by remember { mutableStateOf<WebView?>(null) }
    var canBack by remember { mutableStateOf(false) }
    var canForward by remember { mutableStateOf(false) }
    // No screenshots, screen recording or recents thumbnail while the password is on screen.
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    androidx.compose.runtime.DisposableEffect(activity) {
        activity?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
    }
    // The phone's back gesture steps back through the web pages instead of closing the app.
    BackHandler(canBack) { web?.goBack() }
    // Keyboard and nav bar padding: edge-to-edge turns off adjustResize, so without imePadding the keyboard hides the fields.
    Column(Modifier.fillMaxSize().background(Bg).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("VALOSTAX", Modifier.weight(1f), color = Red, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black)
            IconButton({ web?.goBack() }, enabled = canBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = if (canBack) Ink else Muted.copy(alpha = 0.4f))
            }
            IconButton({ web?.goForward() }, enabled = canForward) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.forward), tint = if (canForward) Ink else Muted.copy(alpha = 0.4f))
            }
            IconButton({ web?.loadUrl(AUTH_URL) }) { Icon(Icons.Filled.Home, stringResource(R.string.login_home), tint = Ink) }
            IconButton({ web?.reload() }) { Icon(Icons.Filled.Refresh, stringResource(R.string.reload), tint = Ink) }
        }
        AnimatedVisibility(loading, enter = fadeIn(), exit = fadeOut()) {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Red)
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    web = this
                    // AndroidView defaults to WRAP_CONTENT, and then the WebView makes CSS 100vh = 0,
                    // which collapses Riot's login form to nothing on some phones.
                    layoutParams = android.view.ViewGroup.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    // Lay the page out at the phone's real width, not a desktop width scaled down.
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.setSupportZoom(false)
                    // Only Riot's web pages: no local files, no content providers, no http mixed in.
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    if (android.os.Build.VERSION.SDK_INT >= 26) settings.safeBrowsingEnabled = true
                    // Ignores taps that come through another app's overlay (tapjacking the login form).
                    filterTouchesWhenObscured = true
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    var done = false
                    fun catchTokens(url: String): Boolean {
                        val u = Uri.parse(url)
                        if (done || u.scheme != "https" || u.host != "playvalorant.com") return false
                        val p = Uri.parse("x://x?" + (u.fragment ?: return false))
                        val access = p.getQueryParameter("access_token") ?: return false
                        val id = p.getQueryParameter("id_token") ?: return false
                        done = true
                        stopLoading()
                        CookieManager.getInstance().flush()
                        onTokens(access, id)
                        return true
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (catchTokens(request.url.toString())) return true
                            // Blocks intent://, file:, http: and other schemes a page could use to leave the login.
                            return request.url.scheme != "https"
                        }

                        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                            loading = !catchTokens(url)
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            loading = false
                        }

                        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                            canBack = view.canGoBack()
                            canForward = view.canGoForward()
                        }
                    }
                    loadUrl(AUTH_URL)
                }
            },
            onRelease = { web = null; it.destroy() },
        )
    }
}
