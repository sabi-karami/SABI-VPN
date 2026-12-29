package com.sabi.vpn.ui

import android.annotation.SuppressLint
import android.net.Uri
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.viewinterop.AndroidView
import com.sabi.vpn.ui.theme.Tone
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONTokener
import kotlin.coroutines.resume

/**
 * Run over and over: the first time in each document it starts listening, and
 * every time it answers with what has been heard, or "". The puzzle is in a
 * frame from verify-api, which tells the page round it when it is solved. The
 * desktop's LISTEN (app/protonwindow.py).
 */
private const val LISTEN = """(function(){
  if (location.origin !== 'https://verify.proton.me') return '';
  if (!window.__relayHeard) {
    var heard = window.__relayHeard = {got: ''};
    window.addEventListener('message', function(e){
      if (e.origin !== 'https://verify-api.proton.me') return;
      var d = e.data;
      if (d && d.type === 'pm_captcha' && typeof d.token === 'string') heard.got = d.token;
    });
  }
  return window.__relayHeard.got;
})()"""

/** What [LISTEN] said, as evaluateJavascript quotes it. */
internal fun heardIn(raw: String?): String = try {
    JSONTokener(raw ?: "").nextValue() as? String ?: ""
} catch (e: Exception) {
    ""
}

/** Whether the captcha's page may go to [address]: only somewhere else of Proton's. */
internal fun protonsOwn(address: String): Boolean {
    val at = Regex("^https://([a-z0-9.-]+)(?:[/?#]|$)").find(address)?.groupValues?.get(1) ?: return false
    return at == "proton.me" || at.endsWith(".proton.me")
}

/**
 * Proton's captcha, in a sheet of the app's over the sign-in form. The page is
 * Proton's own and a person solves it; what is read is the one message that
 * says it is solved, whose token goes with the sign-in.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ProtonCaptchaSheet(
    /** The page, "" for none. A new one is another captcha. */
    url: String,
    lend: suspend () -> Boolean,
    giveBack: () -> Unit,
    onSolved: (String) -> Unit,
    onClose: () -> Unit,
) {
    Sheet(url.isNotEmpty(), "Proton VPN", "Prove you are a person", onClose, scroll = false) {
        // Kept while the sheet sinks away, when [url] is already gone.
        val page = remember { arrayOf(url) }
        if (url.isNotEmpty()) page[0] = url
        key(page[0]) {
            var error by remember { mutableStateOf<String?>(null) }
            var loading by remember { mutableStateOf(true) }
            var ready by remember { mutableStateOf(false) }
            var lent by remember { mutableStateOf(false) }
            var webView by remember { mutableStateOf<WebView?>(null) }
            val arrival = remember { Arrival() }

            DisposableEffect(Unit) {
                onDispose {
                    WebStorage.getInstance().deleteAllData()
                    CookieManager.getInstance().removeAllCookies(null)
                    giveBack()
                }
            }
            LaunchedEffect(Unit) {
                // Before the page exists: a WebView that has started loading
                // on the bare line has already lost.
                lent = lend()
                ready = true
                while (true) {
                    delay(300)
                    val wv = webView ?: continue
                    val token = heardIn(suspendCancellableCoroutine { k ->
                        try { wv.evaluateJavascript(LISTEN) { k.resume(it) } } catch (e: Exception) { k.resume(null) }
                    })
                    if (token.isNotEmpty()) {
                        onSolved(token)
                        break
                    }
                }
            }

            SignInBar(loading, Tone.proton)
            SignInNote(error, bad = true)
            SignInPage(arrival, waiting = error == null, color = Tone.proton) { at ->
                if (ready) AndroidView(
                    modifier = at,
                    factory = { ctx ->
                        WebView(ctx).apply {
                            webView = this
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            // The puzzle is a frame from another of Proton's hosts.
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?, request: WebResourceRequest?,
                                ): Boolean = request?.isForMainFrame == true &&
                                    !protonsOwn((request.url ?: Uri.EMPTY).toString())
                                override fun onPageStarted(view: WebView?, u: String?, favicon: android.graphics.Bitmap?) {
                                    arrival.started()
                                    loading = true
                                    error = null
                                }
                                override fun onPageCommitVisible(view: WebView?, u: String?) = arrival.drawing(view)
                                override fun onReceivedError(
                                    view: WebView?, request: WebResourceRequest?, err: WebResourceError?,
                                ) {
                                    if (request?.isForMainFrame != true) return
                                    arrival.broke()
                                    loading = false
                                    error = if (lent) {
                                        "Proton's page did not load through SABI-VPN. Check the connection, " +
                                            "then sign in again."
                                    } else {
                                        "Proton's page did not load on this line. $FIREFOX_FIRST"
                                    }
                                }
                                override fun onPageFinished(view: WebView?, u: String?) {
                                    loading = false
                                    arrival.finished(view)
                                }
                            }
                            loadUrl(page[0])
                        }
                    },
                    onRelease = { webView = null; it.destroy() },
                )
            }
        }
    }
}
