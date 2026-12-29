package com.sabi.vpn

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration

/**
 * What this copy is running on. One APK serves phones and televisions; the
 * difference is which window opens and what the device is called in a
 * sentence. Read once, as the app starts.
 */
object Device {

    /** Whether the window is the television's: see [read]. */
    @Volatile var tv = false
        internal set

    /** "phone" or "TV", for the sentences both windows share. */
    val word get() = if (tv) "TV" else "phone"

    /** Settings → App → TV layout, for a box that says it is a tablet. */
    const val LAYOUT = "tvLayout"

    fun read(ctx: Context) {
        val forced = ctx.getSharedPreferences("relay", Context.MODE_PRIVATE).getBoolean(LAYOUT, false)
        tv = forced || detected(ctx)
    }

    /**
     * Google's own mark for a television, Amazon's for theirs, the mode the
     * system says it is in, or no touch screen of any kind: some cheap boxes
     * carry none of the first three.
     */
    fun detected(ctx: Context): Boolean {
        val pm = ctx.packageManager
        val mode = ctx.getSystemService(UiModeManager::class.java)?.currentModeType
        return isTv(
            leanback = pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK),
            fire = pm.hasSystemFeature("amazon.hardware.fire_tv"),
            television = mode == Configuration.UI_MODE_TYPE_TELEVISION,
            touch = pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) ||
                pm.hasSystemFeature("android.hardware.faketouch"))
    }

    fun isTv(leanback: Boolean, fire: Boolean, television: Boolean, touch: Boolean) =
        leanback || fire || television || !touch

    /**
     * Whether this may be a TV box that says it is a tablet: a socket for a
     * network cable and nothing to telephone with. The one place TV layout is
     * offered; on a phone it was a switch with nothing to do there.
     */
    fun mayBeBox(ctx: Context) = ctx.packageManager.run {
        mayBeBox(cable = hasSystemFeature("android.hardware.ethernet"),
            telephone = hasSystemFeature(PackageManager.FEATURE_TELEPHONY))
    }

    fun mayBeBox(cable: Boolean, telephone: Boolean) = cable && !telephone

    /** The device as somebody would know it, for the other end of a link. */
    fun name(ctx: Context): String {
        val given = try {
            android.provider.Settings.Global.getString(ctx.contentResolver, "device_name")
        } catch (e: Exception) {
            null
        }
        return given?.trim()?.ifEmpty { null }
            ?: "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim()
    }
}
