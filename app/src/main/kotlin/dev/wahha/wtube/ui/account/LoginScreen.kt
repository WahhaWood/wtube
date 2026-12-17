package dev.wahha.wtube.ui.account

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import dev.wahha.wtube.R
import dev.wahha.wtube.data.AppLocale
import dev.wahha.wtube.data.ErrorLog
import dev.wahha.wtube.data.InputTooLarge
import dev.wahha.wtube.data.account.Account
import dev.wahha.wtube.data.account.Cookies
import dev.wahha.wtube.data.account.SignInException
import dev.wahha.wtube.data.errorDetail
import dev.wahha.wtube.data.readLimited
import dev.wahha.wtube.dpi.Dpi
import dev.wahha.wtube.ui.components.LocalNavigator
import dev.wahha.wtube.ui.components.Notices
import dev.wahha.wtube.ui.components.errorMessage
import dev.wahha.wtube.ui.icon.ArrowBack
import dev.wahha.wtube.ui.icon.ContentPaste
import dev.wahha.wtube.ui.icon.UploadFile
import dev.wahha.wtube.ui.icon.WIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// As SimpMusic signs in: Google's own sign-in page, continuing to YouTube once done.
// Google's pages speak the interface language.
private fun loginUrl(language: String = AppLocale.language): String =
    "https://accounts.google.com/ServiceLogin?service=youtube&uilel=3&passive=true&hl=$language" +
        "&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26app%3Ddesktop%26hl%3D$language" +
        "%26next%3Dhttps%253A%252F%252Fwww.youtube.com%252F"

/**
 * Google's sign-in page in a WebView. Once it lands back on YouTube the WebView holds the session's
 * cookies: they are taken, checked with YouTube and stored, and the WebView's own copy is wiped. If
 * Google refuses an embedded browser, cookies exported from a desktop browser can be pasted instead.
 */
@Composable
fun LoginScreen() {
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    var pasteMode by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val failed = stringResource(R.string.login_failed)
    val badCookies = stringResource(R.string.login_bad_cookies)
    val resources = LocalResources.current

    fun signIn(cookies: Map<String, String>) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                Account.signIn(cookies)
                nav.back()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignInException) {
                error = if (Cookies.canSign(cookies)) failed else badCookies
            } catch (e: Exception) {
                val reason = errorDetail(e)
                Log.w("Login", "Sign-in check failed: $reason")
                ErrorLog.note("[login] sign-in check failed: $reason")
                error = resources.getString(errorMessage(e)) + "\n" + reason
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = nav.back) { Icon(WIcons.ArrowBack, contentDescription = stringResource(R.string.back)) }
            Text(stringResource(R.string.login_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(onClick = { pasteMode = !pasteMode }) {
                Icon(WIcons.ContentPaste, contentDescription = stringResource(R.string.login_cookies))
            }
        }
        error?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (pasteMode) CookiePaste(busy, onSubmit = ::signIn) else LoginWebView(onSignedIn = ::signIn, onGone = nav.back)
            if (busy) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.login_signing_in), modifier = Modifier.padding(top = 12.dp))
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginWebView(onSignedIn: (Map<String, String>) -> Unit, onGone: () -> Unit) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    // The cookie wipe and the proxy answer later: after the screen is gone they must not reopen the proxy or load a page.
    val disposed = remember { booleanArrayOf(false) }
    val rendererGone = remember { booleanArrayOf(false) }
    AndroidView(
        modifier = Modifier.fillMaxSize().imePadding().navigationBarsPadding(),
        factory = { context ->
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                @Suppress("DEPRECATION")
                settings.saveFormData = false
                webView = this
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                webViewClient = object : WebViewClient() {
                    // Only Google's sign-in and YouTube load here; anything else a page links to goes to the browser.
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        if (!request.isForMainFrame) return false
                        val url = request.url
                        if (isSignInOrigin(url)) return false
                        if (request.hasGesture() && url.scheme == "https") {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url)) }
                        }
                        return true
                    }

                    // Some main-frame loads (including POST) skip shouldOverrideUrlLoading.
                    override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                        if (!isSignInOrigin(Uri.parse(url))) view.stopLoading()
                    }

                    // A killed or crashed renderer would take the whole app down unless handled: leave the screen,
                    // whose disposal destroys this WebView, and sign-in can simply be started again.
                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        rendererGone[0] = true
                        ErrorLog.note("[login] web page renderer gone, crashed=${detail.didCrash()}")
                        onGone()
                        return true
                    }

                    override fun onPageFinished(view: WebView, url: String) {
                        // No flag for "taken": a failed check must let a later page try again; signIn skips while busy.
                        if (disposed[0] || rendererGone[0] || view.url != url || !isYouTubeHome(url)) return
                        val cookies = Cookies.parse(CookieManager.getInstance().getCookie(Cookies.ORIGIN).orEmpty())
                        // Google sets the signing cookie on its way back; a page without it is not signed in yet.
                        if (Cookies.canSign(cookies)) onSignedIn(cookies)
                    }
                }
                // Start from a clean browser: no half-finished sign-in or other account left from before.
                WebLoginSession.begin {
                    if (disposed[0]) return@begin
                    // Through the blocking bypass when it runs: the WebView does not use the app's OkHttp.
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                        val proxy = Dpi.webViewProxy()
                        if (proxy != null) {
                            val config = ProxyConfig.Builder().addProxyRule(proxy).build()
                            ProxyController.getInstance().setProxyOverride(config, ContextCompat.getMainExecutor(context)) {
                                if (!disposed[0]) loadUrl(loginUrl())
                            }
                            return@begin
                        }
                    }
                    loadUrl(loginUrl())
                }
            }
        },
    )
    DisposableEffect(Unit) {
        onDispose {
            disposed[0] = true
            Dpi.closeWebViewProxy()
            if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                ProxyController.getInstance().clearProxyOverride({}, {})
            }
            webView?.apply {
                if (!rendererGone[0]) {
                    stopLoading()
                    // Pages and the back list of Google's sign-in stay out of the app's files too.
                    clearCache(true)
                    clearHistory()
                }
                destroy()
            }
            webView = null
            clearWebSession()
        }
    }
}

// Audited login endpoints, including known regional cookie hand-off hosts.
private val LoginHosts = setOf(
    "accounts.google.com", "myaccount.google.com", "www.google.com", "google.com",
    "accounts.youtube.com", "www.youtube.com", "m.youtube.com", "youtube.com",
    "ssl.gstatic.com", "www.gstatic.com",
    "accounts.google.com.ua", "accounts.google.ru", "accounts.google.co.uk",
    "accounts.google.de", "accounts.google.com.br", "www.google.de", "google.com.br",
)

internal fun isSignInHost(host: String?): Boolean = host?.lowercase() in LoginHosts

internal fun isSignInOrigin(uri: Uri): Boolean {
    val url = uri.toString().toHttpUrlOrNull() ?: return false
    return url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() && isSignInHost(url.host)
}

private fun isYouTubeHome(url: String): Boolean {
    val uri = Uri.parse(url)
    return isSignInOrigin(uri) && uri.host in setOf("www.youtube.com", "m.youtube.com", "youtube.com") && uri.path?.startsWith("/signin") != true
}

@Composable
private fun CookiePaste(busy: Boolean, onSubmit: (Map<String, String>) -> Unit) {
    var text by remember { mutableStateOf("") }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        // Off the main thread, and a provider that refuses or a file that is gone is not a crash.
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = context.contentResolver.openInputStream(uri)?.use { it.readLimited(256 * 1024) } ?: error("No input")
                    Cookies.fromUserInput(raw)
                }
            }
            result.onSuccess { text = ""; onSubmit(it) }.onFailure {
                Notices.show(if (it is InputTooLarge) R.string.input_too_large else R.string.cookie_read_failed)
            }
        }
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.login_cookies_help), style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(
            value = text,
            onValueChange = { if (it.length <= 256 * 1024) text = it else Notices.show(R.string.input_too_large) },
            visualTransformation = PasswordVisualTransformation(),
            label = { Text(stringResource(R.string.login_cookies_hint)) },
            // A password keyboard keeps the session out of the keyboard's suggestions and learned words.
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { pickFile.launch(arrayOf("text/*", "application/octet-stream")) }, enabled = !busy) {
                Icon(WIcons.UploadFile, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                Text(stringResource(R.string.login_cookies_file))
            }
            Button(onClick = { onSubmit(Cookies.fromUserInput(text)) }, enabled = !busy && text.isNotBlank()) {
                Text(stringResource(R.string.account_sign_in))
            }
        }
    }
}

/** Forgets everything the sign-in page stored, so the session lives only in the encrypted store. */
fun clearWebSession() = WebLoginSession.clear()

/** Compose disposal is not guaranteed on process death. Mark the profile before loading the first page. */
object WebLoginSession {
    private const val PROFILE = "sign-in-web-profile"
    private const val DIRTY = "needsCleanup"
    private var app: Context? = null
    private var generation = 0L
    private var erasing = false
    private var afterErase: (() -> Unit)? = null

    fun initialize(context: Context) {
        app = context.applicationContext
        if (preferences()?.getBoolean(DIRTY, false) == true) {
            runCatching {
                WebView(context).apply {
                    clearCache(true)
                    destroy()
                }
                clear()
            }.onFailure { ErrorLog.note("[login] interrupted profile cleanup will retry") }
        }
    }

    fun begin(ready: () -> Unit) {
        val prefs = preferences() ?: return
        if (!prefs.edit().putBoolean(DIRTY, true).commit()) return
        val token = ++generation
        erase { if (token == generation) ready() }
    }

    fun clear() {
        val prefs = preferences() ?: return
        val token = ++generation
        erase { if (token == generation) prefs.edit().remove(DIRTY).apply() }
    }

    // Recovery, dismissal and a replacement login can overlap. Only the latest request may open
    // a page or clear the marker, after the in-flight wipe completes.
    private fun erase(done: () -> Unit) {
        afterErase = done
        if (erasing) return
        erasing = true
        WebStorage.getInstance().deleteAllData()
        val cookies = CookieManager.getInstance()
        cookies.removeAllCookies {
            cookies.flush()
            erasing = false
            val callback = afterErase
            afterErase = null
            callback?.invoke()
        }
    }

    private fun preferences() = app?.getSharedPreferences(PROFILE, Context.MODE_PRIVATE)
}
