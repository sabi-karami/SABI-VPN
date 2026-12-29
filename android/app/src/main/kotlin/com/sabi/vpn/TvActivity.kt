package com.sabi.vpn

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.toArgb
import com.sabi.vpn.ui.theme.Palette
import com.sabi.vpn.ui.theme.RelayTheme
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.tv.TvRoot

/**
 * The window on a television: landscape, and driven by a remote. The same
 * core behind it as [MainActivity], and no more its tunnel than the phone's.
 */
class TvActivity : ComponentActivity() {

    private val homeAsks = mutableIntStateOf(0)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeHome(intent)
    }

    private fun takeHome(intent: android.content.Intent?) {
        if (intent?.getBooleanExtra(MainActivity.EXTRA_HOME, false) != true) return
        homeAsks.intValue++
        intent.removeExtra(MainActivity.EXTRA_HOME)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val core = (application as SabiVpnApp).core
        Tone.palette = Palette.of(core.feel.value.theme)
        Tone.signal = core.feel.value.orbColors != "desktop"
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN)
        takeHome(intent)
        // A box closes what is not on the screen for room, and rebuilds the
        // window when SABI-VPN is opened again. That is opening it all the same.
        val saved = savedInstanceState.takeUnless { core.firstWindow() }
        if (MainActivity.launched(saved, intent) || (saved == null &&
                intent?.getBooleanExtra(MainActivity.EXTRA_OPENED, false) == true)) core.opened()
        setContent {
            val bg = Tone.bg
            androidx.compose.runtime.SideEffect {
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(bg.toArgb()))
            }
            RelayTheme { TvRoot(core, homeAsks.intValue) }
        }
    }
}
