package com.sabi.vpn.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.sabi.vpn.data.SS_BAD_2FA
import com.sabi.vpn.data.Said
import com.sabi.vpn.data.SurfsharkCheck
import com.sabi.vpn.data.SurfsharkLogin
import com.sabi.vpn.ui.theme.Shape
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.theme.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONTokener
import kotlin.coroutines.resume

/** How long between two looks at whether the code has been approved. */
private const val EVERY = 3000L

/** Where Surfshark's login and its two-factor step are. */
private const val LOGIN = "https://my.surfshark.com/auth/"

/** And at whether the page is past the login, which costs nothing to ask. */
private const val GLANCE = 500L

/**
 * Whether the page showing is the one that takes a login code, holding another
 * code than [code]. Anywhere else - the login, the two-factor step - somebody
 * may be typing, and is left alone.
 */
internal fun holdsOldCode(address: String, code: String): Boolean {
    val path = address.substringBefore('?').substringBefore('#').trimEnd('/')
    return path.endsWith("/account/login-code") && !address.contains("code=" + code)
}

/** Whether [address] is a page only somebody signed in is shown. */
internal fun signedInAt(address: String): Boolean =
    Regex("^https://my\\.surfshark\\.com/(account|home)([/?#]|$)").containsMatchIn(address)

/**
 * Asked of the page once it is past the login: starts the request the first
 * time and says how it went after that. Once per page, so a refusal leaves
 * the person on the page rather than asking over and over.
 */
private const val LINK = """(function(){
  if (!window.__relayLink) {
    window.__relayLink = {};
    fetch('/home/p_api/v1/account/authorization/link', {
      method: 'POST', credentials: 'same-origin',
      headers: {'content-type': 'application/json'}
    }).then(function(r){ return r.json(); }).then(function(d){
      window.__relayLink = {hash: (d && d.hash) || ''};
    }).catch(function(){});
  }
  return window.__relayLink.hash || '';
})()"""

/**
 * Makes the login fit a phone. Surfshark's page keeps the right half of the
 * screen for a picture however narrow it is: on 2026-12-26 that left the
 * fields 190 of 410 wide, a thousand down, under the cookie notice. This gives
 * the form that half back and scrolls to it, once. A page that keeps no such
 * room is left as it is, and nothing in the form or its check is touched.
 */
private const val TIDY = """(function(){
  var field = document.querySelector('form input:not([type=hidden])');
  if (!field || innerWidth > 700) return '';
  for (var e = field; e && e !== document.body; e = e.parentElement) {
    var room = parseFloat(getComputedStyle(e).paddingRight) || 0;
    if (room < e.clientWidth * 0.25) continue;
    e.style.setProperty('padding-right', '0', 'important');
    [].forEach.call(e.parentElement.children, function(s){
      if (s !== e && !s.innerText.trim() && !s.querySelector('input,button,iframe,a'))
        s.style.setProperty('visibility', 'hidden', 'important');
    });
  }
  var form = field.form || field;
  if (!form.__relaySeen) {
    form.__relaySeen = true;
    form.scrollIntoView({block: 'start'});
  }
  return 'tidy';
})()"""

/** The link hash out of what [LINK] said, as evaluateJavascript quotes it. */
private fun hashIn(raw: String?): String = try {
    Uri.decode(JSONTokener(raw ?: "").nextValue() as? String ?: "")
} catch (e: Exception) {
    ""
}

/**
 * Surfshark's sign-in, on its own page inside a sheet of the app's.
 *
 * It has to be their page: the login API turns programs away, and the form
 * carries a Cloudflare check that only works on Surfshark's own address.
 * Signing in is all there is to do. Past the login, the window asks the page
 * for a link hash - the request Surfshark's own extension makes from there -
 * and that collects the sign-in. Nothing typed is read.
 *
 * If that is ever refused, the page landed on is the one that approves a
 * login code, already filled in, and approving it finishes the sign-in too.
 * A code lasts five minutes, which typing a password and a two-factor code can
 * outlast. A new one is asked for when it runs out, and the page is moved to it
 * once it is on the step that takes a code, never before.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SurfsharkLoginWindow(
    open: Boolean,
    begin: suspend () -> Pair<Said, SurfsharkLogin?>,
    lend: suspend () -> Boolean,
    giveBack: () -> Unit,
    check: suspend (SurfsharkLogin) -> SurfsharkCheck,
    /** The token, and the two-factor code or "" when none was asked for. */
    finish: suspend (String, String) -> Said,
    onClose: () -> Unit,
    onDone: (String) -> Unit,
) {
    // All of it lives inside the sheet, so it is set up when the sheet opens
    // and torn down when it closes.
    Sheet(open, "Accounts", "Sign in to Surfshark", onClose, scroll = false) {
        val scope = rememberCoroutineScope()
        var login by remember { mutableStateOf<SurfsharkLogin?>(null) }
        var error by remember { mutableStateOf<String?>(null) }
        // "starting" asking for a code, "page" the window is up, "otp" Surfshark
        // wants the two-factor code here, "finishing" trading the token, "failed".
        var phase by remember { mutableStateOf("starting") }
        var loading by remember { mutableStateOf(true) }
        var webView by remember { mutableStateOf<WebView?>(null) }
        var lent by remember { mutableStateOf(false) }
        var token by remember { mutableStateOf("") }
        var otp by remember { mutableStateOf("") }
        val arrival = remember { Arrival() }
        // The code the page was last sent to, so it is sent to each only once.
        val sent = remember { arrayOf("") }

        /** Surfshark is out of reach, said with what to do about it. */
        fun lost(): String = if (lent) {
            "Surfshark's page did not load through SABI-VPN. Check the connection, then reopen the sign-in."
        } else {
            "Surfshark's page did not load on this line. $FIREFOX_FIRST"
        }

        fun forgetPage() {
            WebStorage.getInstance().deleteAllData()
            CookieManager.getInstance().removeAllCookies(null)
        }

        suspend fun trade(code: String) {
            phase = "finishing"; loading = true; error = null
            val r = finish(token, code)
            loading = false
            if (r.ok) {
                forgetPage()
                onDone(r.text.ifEmpty { "Signed in to Surfshark." })
                onClose()
            } else {
                error = r.text.ifEmpty { "That sign-in did not go through. Try again." }
                otp = ""
                phase = if (r.code == SS_BAD_2FA) "otp" else "failed"
            }
        }

        DisposableEffect(Unit) { onDispose { giveBack() } }

        // The whole sign-in, in one effect that nothing restarts: keyed on phase,
        // setting phase would cancel the trade halfway (see FirefoxLogin.kt).
        LaunchedEffect(Unit) {
            // Before the page exists: a WebView that has started loading on the
            // bare line has already lost.
            lent = lend()
            // Somebody already signed in would approve the code for the account
            // of the last window rather than the one being added.
            forgetPage()
            val (said, first) = begin()
            if (!said.ok || first == null) {
                error = when {
                    // The core's words for this end in the dialler's own.
                    said.text.startsWith("Could not reach") -> lost()
                    else -> said.text.ifEmpty { "Surfshark did not open a sign-in. Try again." }
                }
                loading = false
                phase = "failed"
                return@LaunchedEffect
            }
            sent[0] = first.code
            login = first
            phase = "page"
            var now: SurfsharkLogin = first
            while (true) {
                // Between two questions to Surfshark, the page is looked at.
                var linked = ""
                var waited = 0L
                while (waited < EVERY && linked.isEmpty()) {
                    delay(GLANCE)
                    waited += GLANCE
                    val wv = webView ?: continue
                    if (!signedInAt(wv.url.orEmpty())) {
                        if (wv.url.orEmpty().startsWith(LOGIN)) wv.evaluateJavascript(TIDY, null)
                        continue
                    }
                    linked = hashIn(suspendCancellableCoroutine { k ->
                        try { wv.evaluateJavascript(LINK) { k.resume(it) } } catch (e: Exception) { k.resume(null) }
                    })
                }
                if (linked.isNotEmpty()) now = now.copy(hash = linked, expiresAt = Long.MAX_VALUE)
                val got = check(now)
                if (got.refused.isNotEmpty()) {
                    error = got.refused; loading = false; phase = "failed"
                    return@LaunchedEffect
                }
                if (!got.waiting && got.token.isNotEmpty()) {
                    token = got.token
                    if (got.otp) { loading = false; error = null; phase = "otp" } else trade("")
                    return@LaunchedEffect
                }
                if (android.os.SystemClock.elapsedRealtime() >= now.expiresAt) begin().second?.let { now = it }
                val page = webView
                if (page != null && sent[0] != now.code && holdsOldCode(page.url.orEmpty(), now.code)) {
                    sent[0] = now.code
                    page.loadUrl(now.url)
                }
            }
        }

        SignInBar(loading, Tone.surfshark)
        SignInNote(error ?: if (phase == "finishing") "Finishing the sign-in…" else null, bad = error != null)

        // The page, the code and the end of it cross over rather than swap.
        AnimatedContent(
            targetState = when (phase) { "starting" -> "page"; else -> phase },
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                fadeIn(tween(Shape.ENTER_MS, easing = Shape.ease)) togetherWith fadeOut(tween(Shape.FADE_MS))
            },
            label = "step",
        ) { step ->
            when (step) {
                "page" -> SignInPage(arrival, waiting = error == null, color = Tone.surfshark) { at ->
                    val url = login?.url
                    if (url != null) {
                        AndroidView(
                            modifier = at,
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    webView = this
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?, request: WebResourceRequest?,
                                        ): Boolean {
                                            // Surfshark's own app link, which a page cannot load.
                                            val scheme = request?.url?.scheme.orEmpty()
                                            return scheme != "https" && scheme != "http"
                                        }
                                        override fun onPageStarted(view: WebView?, u: String?, favicon: android.graphics.Bitmap?) {
                                            arrival.started()
                                            if (phase == "page") { loading = true; error = null }
                                        }
                                        override fun onPageCommitVisible(view: WebView?, u: String?) = arrival.drawing(view)
                                        override fun onReceivedError(
                                            view: WebView?, request: WebResourceRequest?, err: WebResourceError?,
                                        ) {
                                            if (request?.isForMainFrame != true) return
                                            arrival.broke()
                                            loading = false
                                            error = lost()
                                        }
                                        override fun onPageFinished(view: WebView?, u: String?) {
                                            if (phase == "page") loading = false
                                            // Straightened before it is seen, so the
                                            // form does not jump as it arrives.
                                            if (view != null && u.orEmpty().startsWith(LOGIN)) {
                                                view.evaluateJavascript(TIDY) { arrival.finished(view) }
                                            } else arrival.finished(view)
                                        }
                                    }
                                    loadUrl(url)
                                }
                            },
                            onRelease = { webView = null; it.destroy() },
                        )
                    }
                }
                "otp" -> Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text("Surfshark wants the code from your authenticator app.", style = Type.body)
                    Spacer(Modifier.height(12.dp))
                    Field(otp, { otp = it }, "Two-factor code", keyboard = KeyboardType.Number)
                    Spacer(Modifier.height(16.dp))
                    Btn("Continue with the code", {
                        val code = otp.filterNot { it.isWhitespace() }
                        scope.launch { trade(code) }
                    }, modifier = Modifier.fillMaxWidth().height(52.dp), strong = true, enabled = otp.isNotBlank())
                }
                "failed" -> Column(
                    Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally,
                ) {
                    Text("The sign-in did not finish.", style = Type.body)
                    Spacer(Modifier.height(12.dp))
                    Btn("Close", onClose)
                }
                else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Tone.surfshark)
                }
            }
        }
    }
}
