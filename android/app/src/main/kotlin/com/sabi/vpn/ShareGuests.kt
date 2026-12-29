package com.sabi.vpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import relay.Relay

/** A device on the Wi-Fi share: let in, turned away, or waiting for an answer. */
data class ShareGuest(val id: String, val ip: String, val kind: String, val ok: Boolean, val now: Boolean) {
    /** What it calls itself, as far as that is known (deviceKind in mobile/core/guests.go). */
    val called: String get() = when (kind) {
        "" -> "A device"
        "Apple" -> "Apple device"
        "Windows", "Linux" -> "$kind PC"
        else -> kind
    }

    companion object {
        fun list(a: JSONArray?): List<ShareGuest> = List(a?.length() ?: 0) {
            val g = a!!.getJSONObject(it)
            ShareGuest(g.getString("id"), g.optString("ip"), g.optString("kind"), g.optBoolean("ok"), g.optBoolean("now"))
        }
    }
}

/**
 * The devices waiting to be let in, while the connection is shared: asked
 * about in the window when it is in front, by a notification when it is not.
 * A device's page is held for a minute, so this looks once a second.
 */
object ShareGuests {
    private const val CHANNEL = "devices"
    private const val TAG = "guest"
    const val EXTRA_ID = "id"
    const val EXTRA_OK = "ok"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val _asking = MutableStateFlow<List<ShareGuest>>(emptyList())
    val asking: StateFlow<List<ShareGuest>> = _asking.asStateFlow()

    /** The window is in front, and asks by itself. */
    @Volatile var inFront = false

    /** From the start of a share to its end. */
    @Synchronized fun follow(ctx: Context) {
        val app = ctx.applicationContext
        job?.cancel()
        job = scope.launch {
            val shown = HashSet<String>()
            try {
                while (true) {
                    val j = JSONObject(SabiVpnService.lanShareJSON())
                    if (!j.optBoolean("on")) break
                    val now = ShareGuest.list(j.optJSONArray("asking"))
                    _asking.value = now
                    val want = if (inFront) emptyList() else now
                    for (id in shown - want.map { it.id }.toSet()) { manager(app).cancel(TAG, id.hashCode()); shown -= id }
                    for (g in want) if (shown.add(g.id)) {
                        manager(app).notify(TAG, g.id.hashCode(), notification(app, g))
                        // A television shows no notification over what is playing, and does show this.
                        if (Device.tv) withContext(Dispatchers.Main) {
                            Toast.makeText(app, "${g.called} at ${g.ip} wants to use SABI-VPN. Open SABI-VPN to answer.",
                                Toast.LENGTH_LONG).show()
                        }
                    }
                    delay(1000)
                }
            } catch (e: org.json.JSONException) {
                Log.w(SabiVpnService.TAG, "reading who wants in", e)
            } finally {
                _asking.value = emptyList()
                for (id in shown) manager(app).cancel(TAG, id.hashCode())
            }
        }
    }

    fun answer(id: String, ok: Boolean) {
        Relay.answerLANGuest(id, ok)
        _asking.value = _asking.value.filter { it.id != id }
    }

    private fun manager(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    private fun notification(ctx: Context, g: ShareGuest): android.app.Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager(ctx).createNotificationChannel(
                NotificationChannel(CHANNEL, "Devices asking to share", NotificationManager.IMPORTANCE_HIGH))
        }
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        fun say(ok: Boolean) = PendingIntent.getBroadcast(ctx, g.id.hashCode() * 2 + (if (ok) 1 else 0),
            Intent(ctx, GuestReceiver::class.java).putExtra(EXTRA_ID, g.id).putExtra(EXTRA_OK, ok),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_relay)
            .setContentTitle("Let this device in?")
            .setContentText("${g.called} at ${g.ip} wants to use this connection.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "${g.called} at ${g.ip} wants to use this connection. Allow it only if it is yours or you know whose it is."))
            .setContentIntent(open)
            .addAction(0, "Don't allow", say(false))
            .addAction(0, "Allow", say(true))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            // Android takes the address for a link and offers to open it.
            .setAllowSystemGeneratedContextualActions(false)
            .build()
    }
}

/** Allow or Don't allow, pressed on the notification. */
class GuestReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        ShareGuests.answer(intent.getStringExtra(ShareGuests.EXTRA_ID) ?: return,
            intent.getBooleanExtra(ShareGuests.EXTRA_OK, false))
    }
}
