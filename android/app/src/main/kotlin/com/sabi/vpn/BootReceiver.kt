package com.sabi.vpn

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import androidx.core.content.ContextCompat
import com.sabi.vpn.data.Mode

/**
 * Connects as a television starts, for whoever switched that on. Off in the
 * manifest, so that a phone or a TV that never asked is not woken at all;
 * the waiting for a network is the service's ([SabiVpnService.ACTION_BOOT]),
 * because a receiver has only seconds.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action in STARTS) connect(ctx)
    }

    /**
     * A television coming out of standby. Nothing is sent to an app that is
     * not running for that, so this hears it only while Android has kept SABI-VPN
     * in memory - which it does for as long as it was carrying a connection.
     */
    object Waking : BroadcastReceiver() {
        private const val KEY = "connectOnWake"

        fun on(ctx: Context) = ctx.getSharedPreferences("relay", Context.MODE_PRIVATE).getBoolean(KEY, false)

        fun set(ctx: Context, on: Boolean) =
            ctx.getSharedPreferences("relay", Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()

        fun follow(ctx: Context) {
            ContextCompat.registerReceiver(ctx, this, android.content.IntentFilter(Intent.ACTION_SCREEN_ON),
                ContextCompat.RECEIVER_NOT_EXPORTED)
        }

        /** Only what was up before: a connection somebody ended stays ended. */
        override fun onReceive(ctx: Context, intent: Intent) {
            if (!Device.tv || !on(ctx) || !SabiVpnService.wanted(ctx)) return
            val mode = (ctx.applicationContext as SabiVpnApp).core.conn.value.mode
            if (mode != Mode.ON && mode != Mode.BUSY) connect(ctx)
        }
    }

    companion object {
        /** To the chosen server, once there is a network. */
        fun connect(ctx: Context) {
            val core = (ctx.applicationContext as SabiVpnApp).core
            // Android's question can only be answered in a window, and there is
            // nobody to choose a server.
            if (VpnService.prepare(ctx) != null || !core.ready().ok) return
            if (Device.tv && !com.sabi.vpn.ui.isChosen(core.picked.value)) return
            try {
                ContextCompat.startForegroundService(ctx,
                    Intent(ctx, SabiVpnService::class.java).setAction(SabiVpnService.ACTION_BOOT))
            } catch (e: Exception) {
                Log.w(SabiVpnService.TAG, "connecting by itself: ${e.message}")
            }
        }

        /** The second is what some cheap boxes send for a start out of standby. */
        private val STARTS = setOf(Intent.ACTION_BOOT_COMPLETED, "android.intent.action.QUICKBOOT_POWERON")

        private fun self(ctx: Context) = ComponentName(ctx, BootReceiver::class.java)

        fun on(ctx: Context) = ctx.packageManager.getComponentEnabledSetting(self(ctx)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

        fun set(ctx: Context, on: Boolean) = ctx.packageManager.setComponentEnabledSetting(self(ctx),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.DONT_KILL_APP)

        private const val TRIES = 6

        /**
         * How long to wait before connecting again by itself after [why], in
         * milliseconds, or null to leave it. Only a line that is not up yet is
         * worth another go. An account that was turned away gets one, once the
         * server is ready to hear it: knocking before then is what locks it.
         */
        fun again(why: String, tries: Int, now: Long): Long? {
            if (tries >= TRIES) return null
            val until = com.sabi.vpn.ui.turnedAwayUntil(why)
            return when {
                until > 0 -> if (tries == 1) ((until - now).coerceAtLeast(0) + 5) * 1000 else null
                noInternet(why) -> 10_000L * tries
                else -> null
            }
        }

        /** Every server failed for want of a network, by the core's own words for it (failure.go). */
        fun noInternet(why: String) = Regex("all-refused: \\d+ no internet").matches(why.trim())
    }
}
