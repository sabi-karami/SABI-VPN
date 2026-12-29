package com.sabi.vpn

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.res.ResourcesCompat
import com.sabi.vpn.ui.Lands
import com.sabi.vpn.ui.countryName
import java.io.File
import java.io.FileNotFoundException

/**
 * The pictures on [HomeRow]'s cards. A television's home screen is another
 * app and has to be able to open them, so anybody can: there is nothing in
 * them but a country's land and its name.
 */
class CardArt : ContentProvider() {

    override fun onCreate() = true

    override fun getType(uri: Uri) = "image/png"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException()
        val name = uri.lastPathSegment.orEmpty()
        if (mode != "r" || (name != QUICK && !Regex("[a-z]{2}").matches(name))) throw FileNotFoundException(name)
        val file = File(ctx.cacheDir, "cards/$LOOK-$name.png")
        synchronized(CardArt) {
            if (!file.exists()) {
                file.parentFile?.mkdirs()
                val half = File(file.path + ".new")
                half.outputStream().use { draw(ctx, name).compress(Bitmap.CompressFormat.PNG, 100, it) }
                half.renameTo(file)
            }
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<String>?) = 0
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0

    companion object {
        const val QUICK = "quick"

        /** Part of the address: a home screen keeps a picture by it. Up by one when the drawing changes. */
        const val LOOK = 2

        fun uri(ctx: Context, name: String): Uri = Uri.parse("content://${ctx.packageName}.cards/$LOOK/$name")

        private const val W = 640
        private const val H = 360
        /** A shade off black, or on a black home screen a card would have no edge. */
        private const val INK = 0xFF0E0F12.toInt()

        /** The app's own screen, small: the land at the right with the sun on it, and its name at the lower left. */
        private fun draw(ctx: Context, name: String): Bitmap {
            val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            c.drawColor(INK)
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if (name == QUICK) {
                // SABI-VPN's own mark, small and flat over the words.
                for ((r, tint) in listOf(34f to 0xFF61EFBF.toInt(), 27f to INK, 15f to 0xFFF3F1EC.toInt())) {
                    p.color = tint
                    c.drawCircle(72f, 76f, r, p)
                }
            } else Lands.open(ctx, name)?.let {
                val k = minOf(500f / it.shape.w, 400f / it.shape.h)
                val w = it.shape.w * k
                val h = it.shape.h * k
                val x = minOf(W + 24f - w, 420f - w / 2)
                val y = (H - h) / 2 - 24f
                c.drawBitmap(it.day, null, RectF(x, y, x + w, y + h), p)
                Lands.forget()
                // Back to the card's own colour from the left and from below, for the name.
                fun ink(alpha: Int) = INK and 0xFFFFFF or (alpha shl 24)
                p.shader = LinearGradient(40f, 0f, 420f, 0f, ink(0xD0), ink(0), Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)
                p.shader = LinearGradient(0f, 130f, 0f, H.toFloat(), ink(0), ink(0xE8), Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), p)
            }
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFFF5F5F8.toInt()
                typeface = ResourcesCompat.getFont(ctx, R.font.archivo_600)
                letterSpacing = -0.03f
            }
            val whole = if (name == QUICK) "Quick connect" else countryName(name)
            text.textSize = 84f
            // On one line where it fits at a size worth reading, else on two.
            val lines = if (name != QUICK && text.measureText(whole) * 0.72f <= W - 72f) listOf(whole) else lines(whole)
            val wide = lines.maxOf { text.measureText(it) }
            text.textSize = minOf(84f, 84f * (W - 72f) / wide)
            var at = H - 40f - text.textSize * 1.02f * (lines.size - 1)
            for (l in lines) {
                c.drawText(l, 34f, at, text)
                at += text.textSize * 1.02f
            }
            return out
        }

        /** In two, where that leaves the longer one shortest. */
        internal fun lines(name: String): List<String> {
            val words = name.split(' ').filter { it.isNotEmpty() }
            if (words.size < 2) return listOf(name)
            return (1 until words.size).map { listOf(words.take(it).joinToString(" "), words.drop(it).joinToString(" ")) }
                .minBy { two -> two.maxOf { it.length } }
        }
    }
}
