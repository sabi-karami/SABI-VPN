package com.sabi.vpn.data

import com.sabi.vpn.Log
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.sabi.vpn.SabiVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import relay.Relay
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/**
 * Sends this app's web pages out through the connection that is up.
 *
 * SABI-VPN leaves its own process out of its tunnel - it has to, or the socket to
 * the exit would loop back into itself - so a WebView here goes out on the
 * bare line, the very line that cannot reach NordVPN. That is why someone is
 * running SABI-VPN to sign in at all. The API calls behind the sign-in already
 * ride the connection (the core's fetch goes through the live way); a page has
 * no such hook, so it is pointed at a loopback proxy the core opens on the same
 * way out, for as long as the window is open.
 *
 * Process-wide while lent: every WebView in the app uses it, so [giveBack] must
 * follow [lend] when the window closes.
 */
object PageProxy {
    private const val TAG = "PageProxy"
    private val now = Executor { it.run() }

    /**
     * Points WebViews at the live connection. False - and nothing changed -
     * when none is up or this WebView cannot be redirected, in which case the
     * page loads on the line exactly as it did before, which is right for
     * someone who can reach NordVPN without help.
     *
     * With [ownLine], and none up, the page is given the core's line proxy
     * instead: still the bare line, and still false, but Mozilla's addresses
     * are found without trusting the phone's resolver (core/linepage.go). Not
     * when the phone has a proxy of its own, which the page follows by itself.
     *
     * With [hosts] (spaces between) instead, and none up, the line is tried
     * against them first. If it does not reach every one, the page leaves by a
     * server of an account that already works (core/helper.go), and the answer
     * is true: it is off the line.
     */
    suspend fun lend(ownLine: Boolean = false, hosts: String = ""): Boolean = withContext(Dispatchers.Main) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            Log.i(TAG, "this WebView cannot be given a proxy")
            return@withContext false
        }
        val live = withContext(Dispatchers.IO) {
            SabiVpnService.startPageProxy().takeIf { it > 0 }
                ?: if (hosts.isEmpty() || ownProxy()) 0 else openHelper(hosts)
        }
        val port = when {
            live > 0 -> live
            ownLine && !ownProxy() ->
                withContext(Dispatchers.IO) { openLine() }
            else -> 0
        }
        if (port <= 0) return@withContext false
        val config = try {
            ProxyConfig.Builder().addProxyRule("127.0.0.1:$port").build()
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "proxy rule refused", e)
            withContext(Dispatchers.IO) { stopAll() }
            return@withContext false
        }
        suspendCancellableCoroutine { k ->
            ProxyController.getInstance().setProxyOverride(config, now) { k.resume(live > 0) }
        }
    }

    /** Undoes [lend]. Safe when nothing was lent. */
    suspend fun giveBack() = withContext(Dispatchers.Main) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            suspendCancellableCoroutine { k ->
                ProxyController.getInstance().clearProxyOverride(now) { k.resume(Unit) }
            }
        }
        withContext(Dispatchers.IO) { stopAll() }
    }

    /** Whether the phone's Wi-Fi has a proxy set, which a page follows by itself. */
    private fun ownProxy() = !System.getProperty("https.proxyHost").isNullOrEmpty()

    private fun openHelper(hosts: String): Int = try {
        if (Relay.lineReaches(hosts, 5000)) 0 else Relay.openHelperPage().toInt()
    } catch (e: Exception) {
        Log.i(TAG, "no account to go by: ${e.message}")
        0
    }

    private fun openLine(): Int = try {
        Relay.openLinePage().toInt()
    } catch (e: Exception) {
        Log.w(TAG, "opening the line proxy", e)
        0
    }

    private fun stopAll() {
        SabiVpnService.stopPageProxy()
        Relay.closeLinePage()
    }
}
