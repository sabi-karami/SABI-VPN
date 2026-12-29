package com.sabi.vpn.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.viewinterop.AndroidView
import com.sabi.vpn.data.Said
import com.sabi.vpn.ui.theme.Tone
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.resume

/** Mozilla's sign-in page, the one the desktop opens too. */
private const val SIGN_IN = "https://accounts.firefox.com/signin"

/** The title of the page in front of it that checks the browser. */
private const val CHECKING = "Client Challenge"

/**
 * What the screen asks the page once a second: the account Mozilla's page
 * keeps in its own storage, whole, or null. By the name the page gives it,
 * with a look through the rest for the same thing under a name that has
 * changed. Nothing is typed into the page and nothing else is read.
 */
private const val READ = """(function(){
  var v = localStorage.getItem('__fxa_storage.accounts');
  if (v && v.indexOf('sessionToken') >= 0) return v;
  for (var i = 0; i < localStorage.length; i++) {
    var w = localStorage.getItem(localStorage.key(i)) || '';
    if (w.indexOf('"sessionToken"') >= 0) return w;
  }
  return null;
})()"""

/**
 * Firefox VPN's sign-in, on Mozilla's own page inside a sheet of the app's.
 *
 * It is a full-screen sheet like the rest of SABI-VPN's, not a window of its own:
 * the same backdrop, the same bar with a close on it, so signing in does not
 * feel like being sent off somewhere. What fills it is a WebView on Mozilla's
 * page, because Mozilla takes an email and password only from its own page - a
 * login that does not come from a browser is answered by an empty 406. The
 * email, password, captcha and any emailed code all go into that page and no
 * further. Unlike NordVPN's, the page does not finish on an address that
 * carries a token: it keeps the account it signed in to in its own storage, so
 * the sheet reads that, once a second, and closes itself when there is a
 * confirmed account in it. The session token in there is traded for a refresh
 * token for the VPN and spent (see core/firefox.go); what is kept is that
 * refresh token, never the password.
 *
 * While it is open the page goes out through the connection that is up, if one
 * is, and otherwise through the core's line proxy so its hosts are found
 * without trusting the line's resolver (see PageProxy) - the line that cannot
 * reach Mozilla is the reason someone is running SABI-VPN to sign in at all.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun FirefoxLoginWindow(
    open: Boolean,
    lend: suspend () -> Boolean,
    giveBack: () -> Unit,
    session: (String) -> JSONObject,
    finish: suspend (String, String) -> Said,
    onClose: () -> Unit,
    onDone: (String) -> Unit,
) {
    // Everything that follows lives inside the sheet's content, so it is set
    // up when the sheet opens and torn down when it closes - the lend, the
    // watch and the WebView all come and go with it.
    Sheet(open, "Accounts", "Sign in to Firefox", onClose, scroll = false) {
        var error by remember { mutableStateOf<String?>(null) }
        // "starting" taking the line, "page" the sheet is up, "finishing"
        // trading the session, "done" closing on success.
        var phase by remember { mutableStateOf("starting") }
        var loading by remember { mutableStateOf(true) }
        var webView by remember { mutableStateOf<WebView?>(null) }
        var lent by remember { mutableStateOf(false) }
        var heard by remember { mutableStateOf("") }
        val arrival = remember { Arrival(checking = CHECKING) }
        val scope = rememberCoroutineScope()

        DisposableEffect(Unit) { onDispose { giveBack() } }

        LaunchedEffect(Unit) {
            phase = "starting"; loading = true; error = null
            // Before the page exists: a WebView that has started loading on the
            // bare line has already lost.
            lent = lend()
            // An account left in the page's storage by the last sheet would be
            // taken for this one.
            WebStorage.getInstance().deleteAllData()
            CookieManager.getInstance().removeAllCookies(null)
            phase = "page"
        }

        // The watch: ask the page what it has stored, until it holds an account
        // Mozilla has confirmed - or has already moved on to its settings,
        // which is what it does once the emailed code is in.
        LaunchedEffect(phase) {
            if (phase != "page") return@LaunchedEffect
            delay(3000)
            while (phase == "page") {
                val wv = webView
                if (wv != null) {
                    val raw = suspendCancellableCoroutine<String?> { k ->
                        try { wv.evaluateJavascript(READ) { k.resume(it) } } catch (e: Exception) { k.resume(null) }
                    }
                    val text = raw?.let {
                        try { JSONTokener(it).nextValue() as? String } catch (e: Exception) { null }
                    }
                    if (!text.isNullOrEmpty()) {
                        val got = session(text)
                        val settled = got.optBoolean("verified") || wv.url.orEmpty().contains("/settings")
                        if (got.optBoolean("ok") && settled) {
                            // The trade runs in the sheet's own scope, not this
                            // effect's: this effect is keyed on phase, so
                            // setting it below cancels this coroutine - and
                            // with it, when the trade ran here, the trade,
                            // leaving the sheet on "Signed in as" for good.
                            val session = got.optString("session")
                            heard = got.optString("email")
                            phase = "finishing"
                            loading = true
                            scope.launch {
                                val r = finish(session, heard)
                                if (r.ok) {
                                    phase = "done"
                                    WebStorage.getInstance().deleteAllData()
                                    CookieManager.getInstance().removeAllCookies(null)
                                    onDone(r.text.ifEmpty { "Signed in to Firefox VPN." })
                                    onClose()
                                } else {
                                    error = r.text.ifEmpty { "That sign-in did not go through. Try again." }
                                    loading = false
                                    // Left on the page, which still holds the
                                    // account: the next look would only trade
                                    // it again.
                                    phase = "failed"
                                }
                            }
                            return@LaunchedEffect
                        }
                    }
                }
                delay(1000)
            }
        }

        SignInBar(loading, Tone.firefox)
        SignInNote(when {
            error != null -> error
            phase == "finishing" || phase == "done" ->
                if (heard.isEmpty()) "Getting your pass…" else "Signed in as $heard"
            else -> null
        }, bad = error != null)

        SignInPage(arrival, waiting = error == null, color = Tone.firefox) { at ->
            if (phase == "page" || phase == "finishing" || phase == "failed") {
                AndroidView(
                    modifier = at,
                    factory = { ctx ->
                        WebView(ctx).apply {
                            webView = this
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            webViewClient = object : WebViewClient() {
                                override fun onPageStarted(view: WebView?, u: String?, favicon: android.graphics.Bitmap?) {
                                    arrival.started()
                                    if (phase == "page") loading = true
                                }
                                override fun onPageCommitVisible(view: WebView?, u: String?) = arrival.drawing(view)
                                override fun onReceivedError(
                                    view: WebView?, request: WebResourceRequest?, err: WebResourceError?,
                                ) {
                                    if (request?.isForMainFrame != true) return
                                    arrival.broke()
                                    loading = false
                                    error = if (lent) {
                                        "Mozilla's page did not load through SABI-VPN. " +
                                            "Check the connection, then reopen the sign-in."
                                    } else {
                                        "Mozilla's page did not load on this line. Connect SABI-VPN " +
                                            "first (through any provider), then reopen the " +
                                            "sign-in - the page will go through it."
                                    }
                                }
                                override fun onPageFinished(view: WebView?, u: String?) {
                                    if (phase == "page") loading = false
                                    arrival.finished(view)
                                }
                            }
                            loadUrl(SIGN_IN)
                        }
                    },
                    onRelease = { webView = null; it.destroy() },
                )
            }
        }
    }
}
