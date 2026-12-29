package com.sabi.vpn

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.sabi.vpn.data.Mode

/**
 * Brings a television's connection back after Android has killed the process
 * for room.
 *
 * START_STICKY is there for that, and for a VPN it does not work (Android 9
 * and 15, every time): the tun goes with the process, Android lets go of the
 * service for that before it has noticed the death, and what it has let go of
 * is not restarted. A plain service next to it is, on 9, and is then stopped
 * as "idle" before it runs.
 * An alarm outlives the process, and is gone by itself after a force stop or
 * a restart, which are not for this to undo.
 */
class ComebackReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        if (here) {
            // The process that set it is still running, so nothing was killed.
            val mode = (ctx.applicationContext as SabiVpnApp).core.conn.value.mode
            if (mode == Mode.ON || mode == Mode.BUSY) follow(ctx) else here = false
            return
        }
        if (!SabiVpnService.wanted(ctx)) return
        Log.i(SabiVpnService.TAG, "the process was killed while connected; connecting again")
        BootReceiver.connect(ctx)
    }

    companion object {
        /** Not a wake-up: a television asleep has nobody to connect for. */
        private const val EVERY_MS = 60_000L

        /** Whether it was set by this very process. */
        private var here = false

        private fun alarm(ctx: Context) = PendingIntent.getBroadcast(ctx, 0,
            Intent(ctx, ComebackReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        /** For as long as the connection is up, or on its way up. */
        fun follow(ctx: Context) {
            if (!Device.tv) return
            here = true
            ctx.getSystemService(AlarmManager::class.java)
                .set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + EVERY_MS, alarm(ctx))
        }

        fun leave(ctx: Context) {
            if (!Device.tv) return
            here = false
            ctx.getSystemService(AlarmManager::class.java).cancel(alarm(ctx))
        }
    }
}
