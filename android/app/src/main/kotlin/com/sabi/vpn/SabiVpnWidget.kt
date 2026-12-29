package com.sabi.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.widget.RemoteViews
import com.sabi.vpn.data.Conn
import com.sabi.vpn.data.Mode
import com.sabi.vpn.data.SabiVpnCore
import com.sabi.vpn.ui.WidgetArt
import com.sabi.vpn.ui.countryName
import com.sabi.vpn.ui.countryOfPick
import com.sabi.vpn.ui.isChosen
import com.sabi.vpn.ui.theme.Palette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * SABI-VPN on the home screen: the mark itself, with the country's flag for its
 * disc and the connection for its ring. Broken with its moon in the gap when
 * off, going round while it connects, shut once it is up. Pressing the disc
 * connects and disconnects; pressing the words opens the window.
 *
 * The launcher draws this, not the app, and all it can be handed is a
 * description. So every movement is a drawable or an animation the launcher
 * plays on its own when the description changes. Android hands over the whole
 * description every time, and a ViewFlipper told to show what it is already
 * showing plays its entrance again: so nothing is sent unless something
 * changed, and only what changes with every state has an entrance.
 */
class SabiVpnWidget : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
        // The launcher has nothing of what was sent before, or may not have.
        ids.forEach { shown.remove(it) }
        paintSoon(ctx, ids)
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        paintSoon(ctx, intArrayOf(id))

    override fun onDeleted(ctx: Context, ids: IntArray) = ids.forEach { shown.remove(it) }

    /** Off the main thread: it draws, and asks the keystore whether there is an account. */
    private fun paintSoon(ctx: Context, ids: IntArray) {
        val core = (ctx.applicationContext as SabiVpnApp).core
        val wait = goAsync()
        scope.launch {
            try {
                paint(ctx.applicationContext, faceNow(ctx.applicationContext, core), ids)
            } finally {
                wait.finish()
            }
        }
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != PRESS) return super.onReceive(ctx, intent)
        val core = (ctx.applicationContext as SabiVpnApp).core
        // The same call the window's button and the tile make.
        if (core.conn.value.mode == Mode.ON || core.conn.value.mode == Mode.BUSY) {
            core.disconnect()
            return
        }
        val said = if (VpnService.prepare(ctx) != null || Device.tv && !isChosen(core.picked.value)) null else try {
            core.connect(core.picked.value)
        } catch (e: Exception) {
            Log.w(SabiVpnService.TAG, "connecting from the widget: ${e.message}")
            null
        }
        // Android's question, or a missing account: the window's to ask.
        // On a TV the small panel puts it, and goes on to connect.
        if (said?.ok != true) try {
            ctx.startActivity(if (Device.tv && isChosen(core.picked.value) && core.ready().ok)
                Intent(ctx, QuickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else window(ctx))
        } catch (e: Exception) {
            Log.w(SabiVpnService.TAG, "opening from the widget: ${e.message}")
        }
    }

    /** Everything the widget can show. Two equal ones are the same picture. */
    data class Face(
        val mode: Mode, val code: String, val place: String, val state: String,
        val palette: Palette, val able: Boolean,
    )

    private enum class Size { SMALL, ROW, TALL }

    /** What one widget was last sent: its shape, and which side of each flipper is up. */
    internal class Shown(val shape: String) {
        val sides = HashMap<Int, Pair<String, Int>>()
        var face: Face? = null
    }

    companion object {
        private const val PRESS = "com.sabi.vpn.WIDGET_PRESS"

        private val scope = CoroutineScope(Dispatchers.Default)
        private val shown = java.util.concurrent.ConcurrentHashMap<Int, Shown>()

        /** Keeps the widgets on the home screen in step with the app, for as long as it is alive. */
        fun follow(ctx: Context, core: SabiVpnCore) {
            scope.launch {
                combine(core.conn, core.picked, core.feel, core.hasCredentials, core.serverCount) { _, _, _, _, _ ->
                    if (ids(ctx).isEmpty()) null else faceNow(ctx, core)
                }.conflate().distinctUntilChanged().collect { face ->
                    if (face != null) paint(ctx, face, ids(ctx))
                }
            }
        }

        /** The phone was turned, or its text size changed: the sizes are worked out again. */
        fun refit(ctx: Context, core: SabiVpnCore) {
            if (ids(ctx).isNotEmpty()) scope.launch { paint(ctx, faceNow(ctx, core), ids(ctx)) }
        }

        private fun ids(ctx: Context): IntArray = try {
            AppWidgetManager.getInstance(ctx)?.getAppWidgetIds(ComponentName(ctx, SabiVpnWidget::class.java))
        } catch (e: Exception) {
            null
        } ?: IntArray(0)

        private fun faceNow(ctx: Context, core: SabiVpnCore): Face {
            val able = try {
                // A TV connects to what was chosen and to nothing else.
                VpnService.prepare(ctx) == null && core.ready().ok &&
                    (!Device.tv || isChosen(core.picked.value))
            } catch (e: Exception) {
                false
            }
            return face(core.conn.value, core.picked.value, Palette.of(core.feel.value.theme), able,
                SabiVpnService.stalled)
        }

        /** Which picture a connection is. Kept free of Android so that a test can ask it. */
        fun face(conn: Conn, picked: String, palette: Palette, able: Boolean, stalled: Boolean): Face {
            val up = conn.exitAddress.isNotEmpty()
            val own = up && conn.exitProvider.isEmpty()
            val code = (if (up && !own) conn.exitName.take(2) else if (own) "" else countryOfPick(picked)).lowercase()
            return Face(
                mode = conn.mode, code = code, palette = palette, able = able,
                place = when {
                    own -> "Your server"
                    code.isEmpty() -> if (Device.tv) "Choose a server" else "Fastest"
                    else -> countryName(code)
                },
                state = when (conn.mode) {
                    Mode.ON -> "Connected"
                    Mode.BUSY -> if (up && stalled) "Reconnecting…" else "Connecting…"
                    Mode.FAIL -> "Could not connect"
                    Mode.OFF -> "Not connected"
                },
            )
        }

        private fun window(ctx: Context) = Intent(ctx, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_HOME, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP)

        @Synchronized
        private fun paint(ctx: Context, face: Face, ids: IntArray) {
            val manager = AppWidgetManager.getInstance(ctx) ?: return
            for (id in ids) try {
                paintOne(ctx, manager, id, face)
            } catch (e: Exception) {
                Log.w(SabiVpnService.TAG, "painting the widget", e)
            }
        }

        private fun paintOne(ctx: Context, manager: AppWidgetManager, id: Int, face: Face) {
            // The launcher gives both ways up at once: narrow and high is upright.
            val o = manager.getAppWidgetOptions(id)
            val upright = ctx.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
            val w = o.getInt(if (upright) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH
                else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH).takeIf { it > 0 } ?: 180
            val h = o.getInt(if (upright) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT
                else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT).takeIf { it > 0 } ?: 70
            val last = shown[id]
            val (v, now) = dress(ctx, w, h, face, last) ?: return
            // In part once it has been sent whole: Android adds the changes to
            // what it keeps, and hands the launcher all of it either way.
            if (now !== last) manager.updateAppWidget(id, v) else manager.partiallyUpdateAppWidget(id, v)
            shown[id] = now
        }

        /**
         * The widget [w] by [h] dp, and what the launcher will have been told
         * once it is sent: [before] itself when only the changes are in it, a
         * new one when it is whole. Null when there is nothing to say.
         */
        internal fun dress(ctx: Context, w: Int, h: Int, face: Face, before: Shown?): Pair<RemoteViews, Shown>? {
            val size = when {
                w < 140 && h < 140 -> Size.SMALL
                h >= 140 -> Size.TALL
                else -> Size.ROW
            }
            // The row's disc and the tall one's are fixed before Android 12,
            // where nothing sent to a widget can change a view's size.
            val grows = Build.VERSION.SDK_INT >= 31
            val disc = when (size) {
                Size.SMALL -> minOf(w, h).coerceIn(40, 120)
                // Never so large that the words beside it are cut short.
                Size.ROW -> if (grows) (h - 24).coerceAtMost(w - 134).coerceIn(40, 78) else 58
                Size.TALL -> if (grows) (minOf(w, h) * 0.52f).toInt().coerceIn(64, 120) else 84
            }
            // As far from the side as from the top and bottom, up to a point.
            val side = if (grows) ((h - disc) / 2).coerceIn(10, 16) else 10
            val room = when (size) {
                Size.SMALL -> 0
                Size.ROW -> w - (side + disc + 14) - 14
                Size.TALL -> w - 30
            }.coerceAtLeast(40)

            val shape = "$size $disc $side $room ${ctx.resources.configuration.fontScale}"
            val last = before?.takeIf { it.shape == shape }
            if (last != null && last.face == face) return null
            val now = last ?: Shown(shape)

            val v = RemoteViews(ctx.packageName, when (size) {
                Size.SMALL -> R.layout.widget_small
                Size.ROW -> R.layout.widget_row
                Size.TALL -> R.layout.widget_tall
            })
            if (grows) {
                val dp = TypedValue.COMPLEX_UNIT_DIP
                v.setViewLayoutWidth(R.id.widget_disc, disc.toFloat(), dp)
                v.setViewLayoutHeight(R.id.widget_disc, disc.toFloat(), dp)
                if (size == Size.ROW) {
                    v.setViewLayoutMargin(R.id.widget_disc, RemoteViews.MARGIN_START, side.toFloat(), dp)
                    v.setViewLayoutMargin(R.id.widget_words, RemoteViews.MARGIN_START, side + disc + 14f, dp)
                }
            }

            val art = WidgetArt(ctx, face.palette)
            v.flip(now, R.id.widget_flags, R.id.widget_flag_a, R.id.widget_flag_b,
                "${face.code} ${face.mode} ${face.palette}") { art.disc(face.code, face.mode, disc) }
            v.ring(now, face, art)
            if (size != Size.SMALL) {
                v.setInt(R.id.widget_card, "setColorFilter", art.card)
                val big = size == Size.TALL
                // Not a flipper: the name is mostly the same from one state to
                // the next, and should then not move.
                v.setImageViewBitmap(R.id.widget_place, art.place(face.place, room, if (big) 24f else 19f))
                v.flip(now, R.id.widget_states, R.id.widget_state_a, R.id.widget_state_b,
                    "${face.state} ${face.palette}") { art.state(face.state, face.mode, room) }
                v.setContentDescription(R.id.widget_words, "${face.place}, ${face.state}. Open SABI-VPN")
            }

            val open = PendingIntent.getActivity(ctx, 3, window(ctx),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val busy = face.mode == Mode.ON || face.mode == Mode.BUSY
            // With something still to ask for, the press goes to the window
            // itself: a receiver may not always open one.
            val press = if (!busy && !face.able) open else PendingIntent.getBroadcast(ctx, 4,
                Intent(ctx, SabiVpnWidget::class.java).setAction(PRESS)
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            v.setOnClickPendingIntent(android.R.id.background, open)
            v.setOnClickPendingIntent(R.id.widget_disc, press)
            v.setContentDescription(R.id.widget_disc, when (face.mode) {
                Mode.ON -> "Disconnect"
                Mode.BUSY -> "Cancel"
                else -> "Connect, ${face.place}"
            } + if (size == Size.SMALL) ". ${face.state}" else "")

            now.face = face
            return v to now
        }

        /**
         * One of two pictures, the new one always arriving on the side that is
         * not showing. Unchanged, nothing is said about it at all.
         */
        private fun RemoteViews.flip(now: Shown, flipper: Int, a: Int, b: Int, key: String,
                                     draw: () -> android.graphics.Bitmap) {
            val was = now.sides[flipper]
            if (was?.first == key) return
            val side = if (was == null) 0 else 1 - was.second
            setImageViewBitmap(if (side == 0) a else b, draw())
            setDisplayedChild(flipper, side)
            now.sides[flipper] = key to side
        }

        private fun RemoteViews.ring(now: Shown, face: Face, art: WidgetArt) {
            val at = if (face.mode != Mode.BUSY) 0 else if (face.palette.light) 2 else 1
            setDisplayedChild(R.id.widget_rings, at)
            // While it turns, the ring underneath is open: that is what it shuts from.
            val whole = face.mode == Mode.ON
            val tint = art.tint(face.mode)
            if (Build.VERSION.SDK_INT >= 31) {
                setColorStateList(R.id.widget_ring, "setBackgroundTintList", ColorStateList.valueOf(tint))
                setCompoundButtonChecked(R.id.widget_ring, whole)
            } else {
                setImageViewResource(R.id.widget_ring,
                    if (whole) R.drawable.widget_ring_whole else R.drawable.widget_ring_open)
                setInt(R.id.widget_ring, "setColorFilter", tint)
            }
        }
    }
}
