package com.sabi.vpn.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.text.Normalizer
import java.util.Locale

/*
 * A country as its own ground: a relief of the land itself, once by night and
 * once with a low sun on it, and where its towns are on the picture. Made by
 * android/land (ground.py says how) and kept in assets/land.
 */

/** A country's picture: how wide it is to how high, and its towns in parts of one from the top left. */
class LandShape(val w: Int, val h: Int, private val towns: Map<String, Pair<Float, Float>>) {
    /** Null for a town the picture has not: it is on an island left out, or under a name nobody else uses. */
    fun town(name: String): Pair<Float, Float>? = towns[townKey(name)]
        // Windscribe's servers that stand elsewhere: "Fake Mumbai" is shown at Mumbai.
        ?: name.removePrefix("Fake ").takeIf { it != name }?.let(::town)
        // "Sydney 2", "Tokyo - Shibuya": the town first, then what tells it from the others.
        ?: name.split(Regex("[^\\p{L}. ']+|\\s+-\\s+")).firstNotNullOfOrNull { towns[townKey(it)] }

    companion object {
        /** One line of places.txt. */
        fun read(line: String): Pair<String, LandShape>? = try {
            val parts = line.split('|')
            val (code, w, h) = parts[0].split(' ')
            code to LandShape(w.toInt(), h.toInt(), parts.drop(1).associate { t ->
                val (name, x, y) = t.split(' ')
                name to (x.toInt() / 1000f to y.toInt() / 1000f)
            })
        } catch (e: Exception) {
            null
        }
    }
}

/** A town's name with nothing left in it but plain letters, as pack.py writes them. */
fun townKey(name: String): String = Normalizer.normalize(name.lowercase(Locale.ROOT), Normalizer.Form.NFD)
    .filter { it in 'a'..'z' }

/** The two pictures of one country. */
class LandPictures(val code: String, val shape: LandShape, val day: Bitmap, val night: Bitmap)

object Lands {
    private var shapes: Map<String, LandShape>? = null

    /** The one shown last: Home, the list and back again are the same country. */
    private var last: LandPictures? = null

    /** What its files are called: the core's code for Britain is uk, a geolocation's gb. */
    fun name(code: String) = code.lowercase(Locale.ROOT).take(2).let { if (it == "gb") "uk" else it }

    /** Blocking, the first time. */
    fun shape(ctx: Context, code: String): LandShape? = synchronized(this) {
        val all = shapes ?: try {
            ctx.assets.open("land/places.txt").bufferedReader().useLines { l -> l.mapNotNull(LandShape::read).toMap() }
        } catch (e: Exception) {
            emptyMap()
        }.also { shapes = it }
        all[name(code)]
    }

    /** Blocking. Null for a country there is no picture of. */
    fun open(ctx: Context, code: String): LandPictures? {
        val c = name(code)
        synchronized(this) { last?.takeIf { it.code == c }?.let { return it } }
        val shape = shape(ctx, c) ?: return null
        fun picture(which: String) = ctx.assets.open("land/$c.$which.webp").use(BitmapFactory::decodeStream)
        return try {
            LandPictures(c, shape, picture("day") ?: return null, picture("night") ?: return null)
                .also { synchronized(this) { last = it } }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            // A box with little to spare does without the picture, not without the app.
            null
        }
    }

    fun forget() = synchronized(this) { last = null }
}
