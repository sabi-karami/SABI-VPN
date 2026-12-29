package com.sabi.vpn.ui.tv

import android.graphics.BitmapShader
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sabi.vpn.data.Mode
import com.sabi.vpn.ui.LandPictures
import com.sabi.vpn.ui.LandShape
import com.sabi.vpn.ui.Lands
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.theme.Type
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Where a country's picture stands, in dp from the top left of what it is drawn in. */
internal data class LandFrame(val x: Float, val y: Float, val w: Float, val h: Float) {
    fun at(town: Pair<Float, Float>) = Offset(x + w * town.first, y + h * town.second)
}

/**
 * The home screen's place for it: to the right, as large as its shape allows,
 * a wide one running off the edge. [town], where there is one, is kept clear
 * of the words at the left: what goes over the edge for it is the far side.
 */
internal fun homeFrame(shape: LandShape, town: Pair<Float, Float>?): LandFrame {
    val k = minOf(720f / shape.w, 560f / shape.h)
    val w = shape.w * k
    val h = shape.h * k
    val y = (540f - h) / 2 - 6f
    val x = if (w > 640f) 980f - w else minOf(930f - w, 720f - w / 2)
    val aside = if (town == null) 0f else ((if (y + h * town.second > 205f) 548f else 360f) - (x + w * town.first)).coerceAtLeast(0f)
    return LandFrame(x + aside, y, w, h)
}

/** Fitted into [w] by [h] and set against the right edge of something [right] wide, [over] past it. */
internal fun sideFrame(shape: LandShape, w: Float, h: Float, right: Float, top: Float, over: Float): LandFrame {
    val k = minOf(w / shape.w, h / shape.h)
    return LandFrame(right + over - shape.w * k, top + (h - shape.h * k) / 2, shape.w * k, shape.h * k)
}

/** What was read for the country [of]: null in it for one there is no picture of. */
internal class LandRead(val of: String, val art: LandPictures?)

/** The pictures of [code], read off the main thread; the last country's until they are. */
@Composable
internal fun rememberLand(code: String): State<LandRead?> {
    val context = LocalContext.current.applicationContext
    return produceState<LandRead?>(null, code) {
        value = LandRead(code, if (code.isEmpty()) null else withContext(Dispatchers.IO) { Lands.open(context, code) })
    }
}

/**
 * How lit it is. The sun comes up at the server's town when it connects and
 * goes from there; while it tries, a band of light goes over the land; and
 * when it could not, the land is left darker than it was.
 */
@Composable
internal fun ModeLand(art: LandPictures?, mode: Mode, modifier: Modifier = Modifier, town: String = "",
                      frame: (LandShape, Pair<Float, Float>?) -> LandFrame) {
    AnimatedContent(art, modifier, transitionSpec = { fadeIn(tween(600)) togetherWith fadeOut(tween(500)) },
        contentKey = { it?.code }, label = "land") { a ->
        if (a == null) return@AnimatedContent
        val spot = remember(a, town) { a.shape.town(town) }
        val day = remember(a) { Animatable(if (mode == Mode.ON) 1f else 0f) }
        LaunchedEffect(mode == Mode.ON) {
            if (mode == Mode.ON) day.animateTo(1f, tween(1500, easing = GLIDE)) else day.animateTo(0f, tween(700))
        }
        val dim by animateFloatAsState(if (mode == Mode.FAIL) 0.6f else 0.95f, tween(900), label = "dim")
        val trying by animateFloatAsState(if (mode == Mode.BUSY) 1f else 0f, tween(400), label = "trying")
        // Only while it tries: nothing on this screen moves without a reason to.
        val band = if (trying > 0f) rememberInfiniteTransition(label = "band").animateFloat(-0.26f, 1.06f,
            infiniteRepeatable(tween(2300, easing = SWEEP), RepeatMode.Restart), label = "band") else null
        LandCanvas(a, frame(a.shape, spot), Modifier.fillMaxSize(), night = { dim }, reach = { day.value },
            from = { spot?.let { Offset(it.first, it.second) } ?: MIDDLE },
            band = { band?.value }, bandAlpha = { trying })
    }
}

private val SWEEP = CubicBezierEasing(0.45f, 0f, 0.4f, 1f)
internal val MIDDLE = Offset(0.5f, 0.5f)

/**
 * The land by night, and by day as far as the light [reach]es [from] a point
 * of it (in parts of one), or under the [band] going over it. All of it is
 * read while drawing, so what moves redraws this and lays out nothing.
 */
@Composable
internal fun LandCanvas(
    art: LandPictures, frame: LandFrame, modifier: Modifier, night: () -> Float, reach: () -> Float,
    from: () -> Offset, day: () -> Float = { 1f }, band: () -> Float? = { null }, bandAlpha: () -> Float = { 1f },
) {
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG) }
    val picture = remember(art) { BitmapShader(art.day, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
    val matrix = remember { Matrix() }
    val rect = remember { RectF() }
    Canvas(modifier) {
        val x = frame.x.dp.toPx()
        val y = frame.y.dp.toPx()
        val w = frame.w.dp.toPx()
        val h = frame.h.dp.toPx()
        rect.set(x, y, x + w, y + h)
        drawIntoCanvas { c ->
            paint.shader = null
            paint.alpha = (night().coerceIn(0f, 1f) * 255).roundToInt()
            c.nativeCanvas.drawBitmap(art.night, null, rect, paint)

            fun lit(mask: Shader, alpha: Float) {
                matrix.setScale(w / art.day.width, h / art.day.height)
                matrix.postTranslate(x, y)
                picture.setLocalMatrix(matrix)
                paint.shader = ComposeShader(picture, mask, PorterDuff.Mode.DST_IN)
                paint.alpha = (alpha.coerceIn(0f, 1f) * 255).roundToInt()
                c.nativeCanvas.drawRect(rect, paint)
                paint.shader = null
            }
            val far = reach()
            if (far > 0.005f) {
                val at = from()
                val px = w * at.x
                val py = h * at.y
                // To the corner farthest from the town, and a little past it.
                val r = hypot(maxOf(px, w - px), maxOf(py, h - py)) * 1.12f * far
                lit(RadialGradient(x + px, y + py, r.coerceAtLeast(1f), POOL, POOL_AT, Shader.TileMode.CLAMP), day())
            }
            band()?.let { b ->
                // Leaning a little, as light comes over hills.
                val lean = h * 0.14f
                lit(LinearGradient(x + w * b, y + h / 2 + lean / 2, x + w * (b + 0.24f), y + h / 2 - lean / 2,
                    BAND, BAND_AT, Shader.TileMode.CLAMP), 0.9f * bandAlpha())
            }
        }
    }
}

private fun ink(alpha: Float) = (alpha * 255).roundToInt() shl 24
private val POOL = intArrayOf(ink(1f), ink(1f), ink(0.62f), ink(0.16f), 0)
private val POOL_AT = floatArrayOf(0f, 0.2f, 0.5f, 0.82f, 1f)
private val BAND = intArrayOf(0, ink(1f), 0)
private val BAND_AT = floatArrayOf(0f, 0.62f, 1f)

/** The page's own colour coming back in from the left and from below, for the words that stand there. */
internal fun Modifier.veil(solid: Float = 0.06f, half: Float = 0.30f, clear: Float = 0.54f, foot: Float = 0.7f) = drawBehind {
    val bg = Tone.bg
    drawRect(Brush.horizontalGradient(solid to bg, half to bg.copy(alpha = 0.72f), clear to bg.copy(alpha = 0f)))
    drawRect(Brush.verticalGradient(0.66f to bg.copy(alpha = 0f), 1f to bg.copy(alpha = foot)))
}

/**
 * The server's town on its land: a line up from where it is, and at its top
 * what there is to say of it. [at] is null for a town the picture has not:
 * what is said then stands by itself, and claims no place.
 */
@Composable
internal fun Pin(at: Offset?, city: String, line: String, tint: Color, up: Boolean) {
    if (city.isEmpty() && line.isEmpty()) return
    val colour by animateColorAsState(tint, tween(500), label = "pin")
    val tall by animateFloatAsState(if (up) 74f else 60f, tween(900, easing = GLIDE), label = "stem")
    val point = at ?: Offset(690f, 250f)
    // Too near the top for that, it hangs instead.
    val down = point.y < 96f
    val stem = if (at == null) 0f else if (down) 44f else minOf(tall, point.y - 76f)
    val left = point.x > 780f
    if (at != null) Canvas(Modifier.fillMaxSize()) {
        val p = Offset(at.x.dp.toPx(), at.y.dp.toPx())
        val end = p + Offset(0f, (if (down) stem else -stem).dp.toPx())
        drawLine(Brush.linearGradient(listOf(colour, lerpWhite(colour)), p, end), p, end, 1.5.dp.toPx())
        drawCircle(colour, 4.dp.toPx(), p)
    }
    val shape = if (left) RoundedCornerShape(topStart = 5.dp, bottomStart = 5.dp) else RoundedCornerShape(topEnd = 5.dp, bottomEnd = 5.dp)
    val bg = Tone.bg
    Column(Modifier.layout { m, c ->
        val p = m.measure(c.copy(minWidth = 0, minHeight = 0))
        layout(c.maxWidth, c.maxHeight) {
            val x = point.x.dp.roundToPx()
            val y = (point.y + if (down) stem else -stem).dp.roundToPx()
            p.place(if (left) x - p.width else x, if (down) y else y - p.height)
        }
    }.background(bg.copy(alpha = 0.86f), shape).drawBehind {
        val w = 1.5.dp.toPx()
        drawRect(colour, topLeft = Offset(if (left) size.width - w / 2 else -w / 2, 0f), size = Size(w, size.height))
    }.padding(start = 11.dp, end = 12.dp, top = 7.dp, bottom = 7.dp)) {
        if (city.isNotEmpty()) Text(city, style = Type.strong.copy(fontSize = 16.sp, lineHeight = 20.sp), maxLines = 1)
        if (line.isNotEmpty()) Text(line, style = TvType.mono.copy(fontSize = 14.sp, lineHeight = 18.sp, color = colour), maxLines = 1)
    }
}

private fun lerpWhite(c: Color) = androidx.compose.ui.graphics.lerp(c, Tone.text, 0.5f)

/**
 * A country's land behind the list of its servers: a mark for each town there
 * is a server in, and the light where [hot] is, the one the remote is on.
 */
@Composable
internal fun TownsLand(art: LandPictures?, towns: List<String>, hot: String, modifier: Modifier,
                       frame: (LandShape) -> LandFrame) {
    AnimatedContent(art, modifier, transitionSpec = { fadeIn(tween(400)) togetherWith fadeOut(tween(300)) },
        contentKey = { it?.code }, label = "land") { a ->
        if (a == null) return@AnimatedContent
        val f = remember(a) { frame(a.shape) }
        val spots = remember(a, towns) { towns.mapNotNull { t -> a.shape.town(t)?.let { t to it } } }
        val here = remember(a, hot) { a.shape.town(hot) }
        val to = here?.let { Offset(it.first, it.second) } ?: MIDDLE
        val sun = remember(a) { Animatable(to, Offset.VectorConverter) }
        LaunchedEffect(to) { sun.animateTo(to, tween(700, easing = GLIDE)) }
        LandCanvas(a, f, Modifier.fillMaxSize(), night = { 0.8f }, reach = { 0.9f }, from = { sun.value }, day = { 0.62f })
        val lit = Tone.ok
        val ink = Tone.text
        Canvas(Modifier.fillMaxSize()) {
            for ((name, p) in spots) {
                val at = f.at(p).let { Offset(it.x.dp.toPx(), it.y.dp.toPx()) }
                val on = name == hot
                drawCircle(Color.Black.copy(alpha = 0.55f), (if (on) 7.5f else 4.5f).dp.toPx(), at)
                drawCircle(if (on) lit else ink.copy(alpha = 0.85f), (if (on) 5f else 2.5f).dp.toPx(), at)
            }
        }
    }
}
