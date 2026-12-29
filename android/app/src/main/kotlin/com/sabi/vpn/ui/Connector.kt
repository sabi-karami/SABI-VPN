package com.sabi.vpn.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.sabi.vpn.Device
import com.sabi.vpn.data.SabiVpnCore

/**
 * Connecting, with the questions only an Activity can ask on the way: the
 * notifications permission, then Android's VPN consent. The phone's window
 * and the television's both press this.
 */
class Connector internal constructor(
    private val core: SabiVpnCore,
    /** What was asked for, kept across the Activity being rebuilt under the consent window. */
    private val pending: MutableState<String>,
) {

    /** A line to show instead of the usual hint, and whether it is bad news. */
    var said by mutableStateOf<Pair<String, Boolean>?>(null)

    internal lateinit var consent: ManagedActivityResultLauncher<android.content.Intent, androidx.activity.result.ActivityResult>
    internal lateinit var notifications: ManagedActivityResultLauncher<String, Boolean>

    fun connect(code: String) {
        pending.value = code
        said = null
        core.ready().let { if (!it.ok) { said = it.text to true; return } }
        // A television shows no notifications, so there is nothing to ask for.
        if (!Device.tv && core.shouldAskNotifications()) {
            core.askedNotifications()
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        consentThenStart()
    }

    internal fun consentThenStart() {
        val ask = core.consent() ?: return start()
        try {
            consent.launch(ask)
        } catch (e: ActivityNotFoundException) {
            // Some cheap boxes are built without the system's VPN window.
            said = NO_CONSENT_WINDOW to true
        }
    }

    internal fun start() {
        val out = core.connect(pending.value)
        if (!out.ok) said = out.text to true
    }

    companion object {
        val NO_CONSENT_WINDOW get() = "This ${Device.word}'s system was built without Android's VPN permission " +
            "window, so no VPN app can be allowed on it from here."
    }
}

@Composable
fun rememberConnector(core: SabiVpnCore): Connector {
    val pending = rememberSaveable { mutableStateOf("auto") }
    val c = remember(core) { Connector(core, pending) }
    c.consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) c.start() else core.consentRefused()
    }
    c.notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        // Whatever the answer, the connect it interrupted goes ahead.
        c.consentThenStart()
    }
    return c
}
