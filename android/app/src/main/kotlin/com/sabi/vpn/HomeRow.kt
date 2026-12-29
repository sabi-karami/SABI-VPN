package com.sabi.vpn

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.tv.TvContract
import android.os.Build
import androidx.core.content.ContextCompat
import com.sabi.vpn.ui.countryName

/**
 * Quick connect as a row of the television's own home screen: a card for the
 * chosen server and one for each starred country, each opening
 * [QuickActivity]. It is what such a home screen has for widgets, and it is
 * where most people will find this: Google's shows one icon for an app, so
 * [QuickActivity]'s own is not on it.
 *
 * The system shows an app's first row by itself. Taken off there, it stays off.
 */
object HomeRow {

    /** Blocking. Does nothing while the cards are what they were. */
    fun sync(ctx: Context, countries: List<String>, chosen: Boolean) {
        if (!Device.tv || Build.VERSION.SDK_INT < 26 ||
            !ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return
        try {
            put(ctx, countries.take(MOST), chosen)
        } catch (e: Exception) {
            // A box whose maker left the home screen's part of Android out.
            Log.w(SabiVpnService.TAG, "the home screen's row: ${e.message}")
        }
    }

    private const val MOST = 8

    @androidx.annotation.RequiresApi(26)
    private fun put(ctx: Context, countries: List<String>, chosen: Boolean) {
        val prefs = ctx.getSharedPreferences("relay", Context.MODE_PRIVATE)
        val db = ctx.contentResolver
        // No card for a choice nobody has made: it could only open the app.
        val cards = (if (chosen) listOf("" to "Quick connect") else emptyList()) + countries.map { it to countryName(it) }
        val now = "${CardArt.LOOK} ${cards.joinToString(" ") { it.first.ifEmpty { "-" } }}"
        var row = prefs.getLong("homeRow", -1)
        // An app is given its own rows here and nobody else's.
        val rows = mutableMapOf<Long, Boolean>()
        db.query(TvContract.Channels.CONTENT_URI, arrayOf(TvContract.Channels._ID, TvContract.Channels.COLUMN_BROWSABLE),
            null, null, null)?.use { while (it.moveToNext()) rows[it.getLong(0)] = it.getInt(1) != 0 }
        if (row in rows && prefs.getString("homeRowOf", "") == now || row !in rows && cards.isEmpty()) return
        if (row !in rows) {
            // SABI-VPN's data was cleared and the rows outlive that. The one on the
            // screen is taken up again: a second one would not be shown there.
            row = rows.keys.firstOrNull { rows[it] == true } ?: rows.keys.firstOrNull() ?: -1
            for (old in rows.keys - row) db.delete(TvContract.buildChannelUri(old), null, null)
            if (row >= 0) prefs.edit().putLong("homeRow", row).apply()
        }
        if (row < 0) {
            row = ContentUris.parseId(db.insert(TvContract.Channels.CONTENT_URI, ContentValues().apply {
                put(TvContract.Channels.COLUMN_TYPE, TvContract.Channels.TYPE_PREVIEW)
                put(TvContract.Channels.COLUMN_DISPLAY_NAME, "SABI-VPN")
                put(TvContract.Channels.COLUMN_APP_LINK_INTENT_URI,
                    Intent(ctx, TvActivity::class.java).toUri(Intent.URI_INTENT_SCHEME))
            }) ?: return)
            db.openOutputStream(TvContract.buildChannelLogoUri(row))?.use {
                mark(ctx).compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            prefs.edit().putLong("homeRow", row).apply()
            TvContract.requestChannelBrowsable(ctx, row)
        }
        db.delete(TvContract.buildPreviewProgramsUriForChannel(row), null, null)
        cards.forEachIndexed { i, (code, name) ->
            db.insert(TvContract.PreviewPrograms.CONTENT_URI, ContentValues().apply {
                put(TvContract.PreviewPrograms.COLUMN_CHANNEL_ID, row)
                put(TvContract.PreviewPrograms.COLUMN_TYPE, TvContract.PreviewPrograms.TYPE_CLIP)
                put(TvContract.PreviewPrograms.COLUMN_TITLE, name)
                put(TvContract.PreviewPrograms.COLUMN_SHORT_DESCRIPTION,
                    if (code.isEmpty()) "Connects to what you chose" else "Connects to $name")
                put(TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI,
                    CardArt.uri(ctx, code.ifEmpty { CardArt.QUICK }).toString())
                put(TvContract.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
                    TvContract.PreviewPrograms.ASPECT_RATIO_16_9)
                put(TvContract.PreviewPrograms.COLUMN_INTENT_URI, Intent(ctx, QuickActivity::class.java)
                    .setAction(Intent.ACTION_VIEW).putExtra(QuickActivity.EXTRA_COUNTRY, code)
                    .toUri(Intent.URI_INTENT_SCHEME))
                // The heaviest comes first.
                put(TvContract.PreviewPrograms.COLUMN_WEIGHT, cards.size - i)
            })
        }
        prefs.edit().putString("homeRowOf", now).apply()
    }

    private fun mark(ctx: Context): Bitmap {
        val out = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
        ContextCompat.getDrawable(ctx, R.mipmap.ic_quick)?.run {
            setBounds(0, 0, 160, 160)
            draw(Canvas(out))
        }
        return out
    }
}
