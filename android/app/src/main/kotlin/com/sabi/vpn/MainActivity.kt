package com.sabi.vpn

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.graphics.toArgb
import com.sabi.vpn.ui.Root
import com.sabi.vpn.ui.theme.RelayTheme
import com.sabi.vpn.ui.theme.Palette
import com.sabi.vpn.ui.theme.Tone

/**
 * The window. Everything it shows is Compose; everything it knows comes from
 * [SabiVpnApp.core]. The tunnel is not this Activity's - closing the window is
 * not disconnecting.
 */
class MainActivity : ComponentActivity() {

    private var barsFor: Palette? = null

    /**
     * Counts "open on the home screen" requests - the notification's tap.
     * Root closes whatever sheet is open when it changes: the sheets are
     * remembered across the Activity being rebuilt, which is right for a
     * rotation and wrong for a tap on the notification, which then reopened
     * whatever was last up (the set-aside sheet, as often as not).
     */
    private val homeAsks = androidx.compose.runtime.mutableIntStateOf(0)

    /** A television's code was scanned: where it is, and the key to talk to it with. */
    private val linkTo = androidx.compose.runtime.mutableStateOf<com.sabi.vpn.link.LinkAddress?>(null)

    private fun takeLink(intent: android.content.Intent?) {
        val link = intent?.data?.toString() ?: return
        if (intent.data?.scheme != com.sabi.vpn.link.LinkAddress.SCHEME) return
        intent.data = null
        linkTo.value = com.sabi.vpn.link.LinkAddress.parse(link)
        if (linkTo.value == null) android.widget.Toast.makeText(this,
            "That code is not from SABI-VPN on a TV. Scan it again.", android.widget.Toast.LENGTH_LONG).show()
    }

    private fun takeHome(intent: android.content.Intent?) {
        if (intent?.getBooleanExtra(EXTRA_HOME, false) == true) {
            homeAsks.intValue++
            intent.removeExtra(EXTRA_HOME)
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeHome(intent)
        takeLink(intent)
    }

    private fun paintBars() {
        if (barsFor == Tone.palette) return
        barsFor = Tone.palette
        val bg = Tone.bg.toArgb()
        if (Tone.light) {
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT,
                    android.graphics.Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.light(bg, bg),
            )
        } else {
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.dark(bg),
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A plain launcher on a TV box, or the notification: the same app,
        // in the window made for a remote.
        if (Device.tv) {
            startActivity(android.content.Intent(this, TvActivity::class.java)
                .putExtra(EXTRA_HOME, intent?.getBooleanExtra(EXTRA_HOME, false) == true)
                .putExtra(EXTRA_OPENED, launched(savedInstanceState, intent))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
            return
        }
        val core = (application as SabiVpnApp).core
        // Before the first frame, so a Black or Graphite theme does not open
        // on one frame of Midnight - and before the bars take their colour.
        Tone.palette = Palette.of(core.feel.value.theme)
        Tone.signal = core.feel.value.orbColors != "desktop"
        paintBars()
        // Only a fresh launch: a rebuild after rotation carries the old intent.
        if (savedInstanceState == null || intent?.getBooleanExtra(EXTRA_HOME, false) == true) takeHome(intent)
        if (savedInstanceState == null) takeLink(intent)
        if (launched(savedInstanceState, intent)) core.opened()
        setContent {
            // The bars and the window behind Compose follow the theme as it
            // changes: dark icons on a light page, and no dark flash under it.
            // Read here so a change of theme recomposes this and repaints them.
            val palette = Tone.palette
            androidx.compose.runtime.SideEffect {
                paintBars()
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Tone.bg.toArgb()))
            }
            RelayTheme {
                Root(core, homeAsks.intValue, linkTo.value) { linkTo.value = it }
            }
        }
    }

    companion object {
        /** On an Intent that opens this: show the home screen, nothing over it. */
        const val EXTRA_HOME = "home"

        /** On the Intent that hands over to [TvActivity]: this was the app being opened. */
        const val EXTRA_OPENED = "opened"

        /**
         * Whether an Activity being created is the app being opened from its
         * icon, rather than rebuilt, or shown for a notification or a link.
         */
        fun launched(saved: Bundle?, intent: android.content.Intent?) =
            saved == null && intent?.action == android.content.Intent.ACTION_MAIN
    }
}
