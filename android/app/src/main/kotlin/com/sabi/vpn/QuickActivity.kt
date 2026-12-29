package com.sabi.vpn

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.sabi.vpn.data.Mode
import com.sabi.vpn.data.SabiVpnCore
import com.sabi.vpn.ui.countryOfPick
import com.sabi.vpn.ui.isChosen
import com.sabi.vpn.ui.theme.Palette
import com.sabi.vpn.ui.theme.RelayTheme
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.tv.TvQuick
import kotlinx.coroutines.launch

/**
 * Quick connect on a television, from [HomeRow]'s cards or an icon of its
 * own: a small panel over whatever is up, connecting as it opens. With a
 * connection up already it only shows it, or goes to the country its card
 * was for; it can never be what ended one. What it cannot do by itself - an
 * account, a server - is the window's.
 */
class QuickActivity : ComponentActivity() {

    /** Where to, once Android's question is answered; kept through this being rebuilt under it. */
    private var asking = ""

    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val core = (application as SabiVpnApp).core
        val to = asking
        asking = ""
        if (r.resultCode != RESULT_OK) core.consentRefused()
        else if (!core.connect(to).ok) return@registerForActivityResult openWindow()
        if (!shown) show(core, r.resultCode == RESULT_OK)
    }
    private var shown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val core = (application as SabiVpnApp).core
        if (!Device.tv) return openWindow()
        asking = savedInstanceState?.getString("asking").orEmpty()
        if (asking.isNotEmpty()) return
        val up = core.conn.value.mode.let { it == Mode.ON || it == Mode.BUSY }
        val to = intent.getStringExtra(EXTRA_COUNTRY).orEmpty()
        if (to.isEmpty() || savedInstanceState != null) return begin(core, savedInstanceState == null && !up)
        lifecycleScope.launch {
            // Starred ones only: any app on the television can start this.
            val star = core.stars().firstOrNull { it.country == to } ?: return@launch openWindow()
            val there = up && countryOfPick(core.picked.value).lowercase() == to
            if (!there) core.remember(star.pick)
            begin(core, !there)
        }
    }

    private fun begin(core: SabiVpnCore, connect: Boolean) = when {
        !connect -> show(core, false)
        connect(core, core.picked.value) -> if (asking.isEmpty()) show(core, true) else Unit
        else -> openWindow()
    }

    private fun show(core: SabiVpnCore, began: Boolean) {
        shown = true
        Tone.palette = Palette.of(core.feel.value.theme)
        Tone.signal = core.feel.value.orbColors != "desktop"
        setContent {
            RelayTheme {
                TvQuick(core, began, onConnect = { if (!connect(core, it)) openWindow() },
                    onWindow = ::openWindow, onClose = ::finish)
            }
        }
    }

    /** Left for something else, it is over: the icon starts a new one. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && asking.isEmpty()) finish()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("asking", asking)
    }

    /**
     * Whether it could be started at all, or Android is asked first: that is
     * its own window, over this one, and no reason to open SABI-VPN's. To what
     * somebody chose only, as everywhere on a TV.
     */
    private fun connect(core: SabiVpnCore, code: String): Boolean {
        if (!isChosen(code) || !core.ready().ok) return false
        val ask = core.consent() ?: return core.connect(code).ok
        return try {
            asking = code
            consent.launch(ask)
            true
        } catch (e: ActivityNotFoundException) {
            asking = ""
            false
        }
    }

    private fun openWindow() {
        startActivity(Intent(this, if (Device.tv) TvActivity::class.java else MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_HOME, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }

    companion object {
        /** On an Intent that opens this: the country to go to, and not the chosen server. */
        const val EXTRA_COUNTRY = "country"

        /**
         * The icon among a phone's, for a box whose home screen is a phone's:
         * those show nothing made for televisions. Off in the manifest, so
         * that a phone never has it.
         */
        fun offer(ctx: Context) {
            val icon = ComponentName(ctx, "com.sabi.vpn.QuickIcon")
            val want = if (Device.tv && !ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK))
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            try {
                if (ctx.packageManager.getComponentEnabledSetting(icon) != want)
                    ctx.packageManager.setComponentEnabledSetting(icon, want, PackageManager.DONT_KILL_APP)
            } catch (e: Exception) {
                Log.w(SabiVpnService.TAG, "the quick connect icon: ${e.message}")
            }
        }
    }
}
