package com.sabi.vpn.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Build
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import com.sabi.vpn.R
import com.sabi.vpn.data.Mode
import com.sabi.vpn.ui.theme.Palette
import kotlin.math.ceil

/**
 * The still parts of the home-screen widget, as pictures. The words are
 * pictures too: a launcher draws a widget's text in its own fonts and will
 * not load ours, and the name beside the flag is the app's voice.
 *
 * The colours are Tone's, asked by palette rather than through Tone: its own
 * palette is the window's, which may not have been opened in this process.
 */
class WidgetArt(private val ctx: Context, private val palette: Palette) {

    private val metrics = ctx.resources.displayMetrics
    private val light = palette.light
    // Large text is followed as far as one row of a home screen has room for it.
    private val scale = ctx.resources.configuration.fontScale.coerceIn(0.85f, 1.3f)

    /** The page's own colour; on a light page the cards', which is white. */
    val card: Int = (if (light) palette.surface else palette.bg).toArgb()

    private val ink = if (light) 0xFF16171D.toInt() else 0xFFF5F5F8.toInt()

    fun tint(mode: Mode): Int = when (mode) {
        Mode.ON -> if (light) 0xFF0C9C72 else 0xFF61EFBF
        Mode.BUSY -> if (light) 0xFFB7791F else 0xFFFFC761
        Mode.FAIL -> if (light) 0xFFD23B54 else 0xFFFF8F9B
        Mode.OFF -> if (light) 0xFF7A7F8E else 0xFF8E909E
    }.toInt()

    /**
     * The country's flag as cloth, cut round, on a disc of the page's colour
     * that the ring is drawn over. Its colour is the connection: none when
     * off, some while it tries, all of it once it is up.
     */
    fun disc(code: String, mode: Mode, dp: Int): Bitmap {
        val side = (dp * metrics.density).toInt().coerceIn(48, 480)
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply { density = metrics.densityDpi }
        val canvas = Canvas(out)
        val mid = side / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.color = card
        canvas.drawCircle(mid, mid, mid, paint)

        val r = side * FLAG
        val flag = clothBitmap(ctx, code)?.asAndroidBitmap()
        if (flag == null) {
            // Nowhere in particular: the disc of the mark itself.
            paint.color = if (mode == Mode.ON) tint(mode) else ink
            paint.alpha = if (mode == Mode.OFF || mode == Mode.FAIL) 90 else 235
            canvas.drawCircle(mid, mid, r, paint)
            return out
        }
        val (colour, bright) = when (mode) {
            Mode.ON -> 0.95f to 0.85f
            Mode.BUSY -> 0.45f to 0.7f
            else -> 0f to if (light) 0.86f else 0.6f
        }
        val tone = ColorMatrix().apply {
            setSaturation(colour)
            postConcat(ColorMatrix().apply { setScale(bright, bright, bright, 1f) })
        }
        paint.color = -0x1000000
        paint.shader = cover(flag, mid, r)
        paint.colorFilter = ColorMatrixColorFilter(tone)
        canvas.drawCircle(mid, mid, r, paint)
        paint.colorFilter = null
        silkBitmap(ctx)?.asAndroidBitmap()?.let {
            paint.shader = cover(it, mid, r)
            paint.alpha = 107
            if (Build.VERSION.SDK_INT >= 29) paint.blendMode = BlendMode.HARD_LIGHT
            else paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.OVERLAY)
            canvas.drawCircle(mid, mid, r, paint)
            paint.xfermode = null
            paint.alpha = 255
        }
        // Rounder at its edge than a circle cut out of paper.
        paint.shader = RadialGradient(mid, mid * 0.92f, r * 1.1f, intArrayOf(0, 0, 0x47000000),
            floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(mid, mid, r, paint)
        return out
    }

    /** [img] filling the disc, cropped to its middle. */
    private fun cover(img: Bitmap, mid: Float, r: Float) =
        BitmapShader(img, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            val k = 2 * r / minOf(img.width, img.height)
            setLocalMatrix(Matrix().apply {
                setScale(k, k)
                postTranslate(mid - img.width * k / 2, mid - img.height * k / 2)
            })
        }

    fun place(text: String, room: Int, sp: Float) = line(text, room, sp, 13f, R.font.plex_sans_700, ink, -0.015f)

    fun state(text: String, mode: Mode, room: Int) = line(text, room, 13f, 10.5f, R.font.plex_sans_500, tint(mode), 0f)

    /** One line of text as a picture, made smaller to fit before it is cut short. */
    private fun line(text: String, room: Int, sp: Float, least: Float, font: Int, colour: Int, spacing: Float): Bitmap {
        val wide = room * metrics.density
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = ResourcesCompat.getFont(ctx, font)
            color = colour
            letterSpacing = spacing
        }
        var size = sp
        do {
            paint.textSize = size * scale * metrics.density
            size -= 0.5f
        } while (paint.measureText(text) > wide && size >= least)
        val said = TextUtils.ellipsize(text, paint, wide, TextUtils.TruncateAt.END).toString()
        // As high as the size it was meant to be, so a long name does not
        // move the line under it.
        val box = Paint(paint).apply { textSize = sp * scale * metrics.density }.fontMetrics
        val high = ceil(box.descent - box.ascent).toInt()
        val out = Bitmap.createBitmap(ceil(paint.measureText(said)).toInt().coerceAtLeast(1) + 2, high,
            Bitmap.Config.ARGB_8888).apply { density = metrics.densityDpi }
        Canvas(out).drawText(said, 0f, -box.ascent, paint)
        return out
    }

    private companion object {
        /** The flag's radius, of the whole widget's side: the ring is at 0.43. */
        const val FLAG = 0.355f
    }
}
