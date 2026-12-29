package com.sabi.vpn.ui

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import com.sabi.vpn.R
import com.sabi.vpn.data.Traffic
import com.sabi.vpn.ui.theme.Tone
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.pow

/**
 * The line over the orb between its two short rules: what the relay is doing,
 * and the GitHub mark that takes its place ([MarkPlan] says when). The
 * desktop's `.home-eyebrow` and `app/ui/mark.js`, motion for motion.
 *
 * Drawn by hand on one canvas, so nothing is laid out again while it moves
 * and a frame costs one drawing. The running together of the letters is
 * worked out here rather than by the system's blur, which Android has only
 * since version 12. At rest nothing here runs.
 */
@Composable
internal fun MarkLine(word: String, on: Boolean, traffic: Traffic, unseen: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val density = LocalDensity.current
    // A large font setting enlarges it, but only as far as its row has room.
    val size = with(density) { min(12.sp.toPx(), 15.dp.toPx()) }
    val dp = density.density
    val pen = remember(size, dp) {
        MarkPen(ResourcesCompat.getFont(context, R.font.plex_sans_600) ?: Typeface.DEFAULT_BOLD, size, dp)
    }
    val plan = remember { MarkPlan(word, on) }
    val poke = remember { Channel<Unit>(Channel.CONFLATED) }
    var now by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }

    LaunchedEffect(word, on) { plan.say(word, on, SystemClock.uptimeMillis()); poke.trySend(Unit) }
    LaunchedEffect(traffic) { if (traffic.live) { plan.feed(traffic.downRate, SystemClock.uptimeMillis()); poke.trySend(Unit) } }
    LaunchedEffect(unseen) {
        // Animations switched off in the phone's settings: it changes without one.
        val still = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        while (true) {
            val at = SystemClock.uptimeMillis()
            plan.step(at, unseen || still)
            now = at
            if (!unseen && plan.moving(at)) withFrameNanos { }
            else plan.wake(at).let { if (it == null) poke.receive() else withTimeoutOrNull(it) { poke.receive() } }
        }
    }

    val ink = MarkInk(Tone.textMuted.toArgb(), Tone.text.toArgb(), Tone.ok.toArgb(), Tone.wash.copy(alpha = 0.28f).toArgb())
    Canvas(modifier.semantics { contentDescription = word }) {
        val at = now
        drawIntoCanvas { pen.draw(it.nativeCanvas, this.size.width, this.size.height, plan, at, ink) }
    }
}

/** The line's colours: the word's, the mark's, what is running through it, and the rules'. */
internal class MarkInk(val word: Int, val mark: Int, val live: Int, val rule: Int)

private val OUT = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
private val IN_OUT = CubicBezierEasing(0.7f, 0f, 0.2f, 1f)
private val EASE_IN = CubicBezierEasing(0.42f, 0f, 1f, 1f)
private val GATHER = CubicBezierEasing(0.7f, 0f, 0.3f, 1f)
private val POUR = CubicBezierEasing(0.25f, 1.15f, 0.4f, 1f)
private val DRAWN = CubicBezierEasing(0.5f, 0f, 0.3f, 1f)
private val RUN = CubicBezierEasing(0.4f, 0f, 0.6f, 1f)
private val RISEN = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

/** How far through [lasts] ms begun at [from] the time [t] is, eased. */
private fun Easing.at(t: Float, from: Float, lasts: Float) = transform(((t - from) / lasts).coerceIn(0f, 1f))
private fun mix(a: Float, b: Float, p: Float) = a + (b - a) * p

/** Draws the line for any moment of a [MarkPlan]. Every length is the desktop's pixel, [c]. */
internal class MarkPen(face: Typeface, size: Float, private val dp: Float) {
    private val c = size / 11f

    /** One letter, or the mark, and where it stands from the middle of its layer. */
    private class Part(val text: String?, val left: Float, val wide: Float) { val mid get() = left + wide / 2 }
    private class Layer(val parts: List<Part>, val wide: Float, val size: Float)

    private val ink = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { typeface = face }
    private val flat = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val light = Paint()
    private val caps = android.graphics.Rect().let { r ->
        ink.textSize = 100f; ink.getTextBounds("H", 0, 1, r); r.height() / 100f
    }

    // mark-github-16 from Primer Octicons, MIT (app/ui/OCTICONS-LICENSE.txt), in its own 16-unit box
    private val cat: Path = PathParser().parsePathString(OCTICON).toPath().asAndroidPath()
    private val outline = PathMeasure(cat, true)
    private val drawn = Path()

    private val handle = layer(HANDLE, 12.5f * c, 0.1f, withMark = true)
    private var word = layer("", size, 0.32f)
    private var wordIs = ""

    private fun layer(text: String, size: Float, spacing: Float, withMark: Boolean = false): Layer {
        ink.textSize = size
        var x = 0f
        val at = ArrayList<Part>()
        if (withMark) { at += Part(null, 0f, MARK * c); x = (MARK + 7) * c }
        for (ch in text) {
            val w = ink.measureText(ch.toString())
            at += Part(ch.toString(), x, w)
            x += w + spacing * size
        }
        val wide = if (text.isEmpty()) 0f else x - spacing * size
        return Layer(at.map { Part(it.text, it.left - wide / 2, it.wide) }, wide, size)
    }

    fun draw(canvas: Canvas, width: Float, height: Float, plan: MarkPlan, now: Long, ink: MarkInk) {
        if (plan.word != wordIs) { wordIs = plan.word; word = layer(wordIs, c * 11, 0.32f) }
        val to = if (plan.mark) handle else word
        val from = if (plan.mark) word else handle
        val t = (now - plan.since).toFloat()
        val room = when (plan.way) {
            null -> to.wide
            MarkPlan.Way.MERCURY -> mercuryRoom(t, from.wide, to.wide, plan.mark)
            MarkPlan.Way.DECODE -> mix(from.wide, to.wide, IN_OUT.at(t, 300f, 420f))
        }
        canvas.save()
        // The longest word on a narrow phone: smaller rather than cut.
        val whole = room + 2 * (GAP + RULE) * dp
        val k = min(1f, width / whole)
        canvas.scale(k, k, width / 2, height / 2)
        canvas.translate(width / 2, height / 2)
        rules(canvas, room, plan, now, ink)
        when (plan.way) {
            null -> {
                val p = RISEN.at((now - plan.wordAt).toFloat(), 0f, MarkPlan.RISE.toFloat())
                canvas.translate(0f, if (plan.mark) 0f else 4 * c * (1 - p))
                for (part in to.parts) whole(canvas, to, part, if (plan.mark) ink.mark else ColorUtils.setAlphaComponent(ink.word, (255 * p).toInt()))
            }
            MarkPlan.Way.MERCURY -> mercury(canvas, height, from, to, t, plan.mark, ink)
            MarkPlan.Way.DECODE -> decode(canvas, from, to, t, plan.mark, plan.since, ink)
        }
        canvas.restore()
    }

    private fun letter(canvas: Canvas, layer: Layer, text: String, x: Float, color: Int) {
        ink.textSize = layer.size
        ink.color = color
        canvas.drawText(text, x, caps * layer.size / 2, ink)
    }

    private fun mark(canvas: Canvas, left: Float, color: Int, lid: Float = 0f) {
        canvas.save()
        canvas.translate(left, -MARK * c / 2)
        canvas.scale(MARK * c / 16, MARK * c / 16)
        flat.color = color
        canvas.drawPath(cat, flat)
        if (lid > 0) canvas.drawCircle(8f, 8f, lid, flat)
        canvas.restore()
    }

    private fun whole(canvas: Canvas, layer: Layer, part: Part, color: Int) =
        if (part.text == null) mark(canvas, part.left, color) else letter(canvas, layer, part.text, part.left, color)

    /** The rules either side, and the light that runs in along them. */
    private fun rules(canvas: Canvas, room: Float, plan: MarkPlan, now: Long, ink: MarkInk) {
        val near = room / 2 + GAP * dp
        val long = RULE * dp
        val thick = dp.coerceAtLeast(1f)
        flat.color = ink.rule
        canvas.drawRect(-near - long, -thick / 2, -near, thick / 2, flat)
        canvas.drawRect(near, -thick / 2, near + long, thick / 2, flat)
        val since = (now - plan.flowAt).toFloat()
        val faded = (since / MarkPlan.FLOW_FADE).coerceIn(0f, 1f).let { if (plan.flowing) it else 1 - it }
        if (faded <= 0f) return
        val run = mix(-1f, 1f, RUN.at((now % 950).toFloat(), 0f, 950f)) * long
        for (side in floatArrayOf(-1f, 1f)) {
            val head = side * (near) - side * run          // the end that leads, towards the middle
            val tail = head + side * long
            light.shader = LinearGradient(tail, 0f, head, 0f,
                intArrayOf(ColorUtils.setAlphaComponent(ink.live, 0), ink.live, ink.mark), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
            light.alpha = (255 * faded).toInt()
            val from = maxOf(near, min(abs(head), abs(tail)))
            val to = min(near + long, maxOf(abs(head), abs(tail)))
            if (to > from) canvas.drawRect(min(side * from, side * to), -thick / 2, maxOf(side * from, side * to), thick / 2, light)
        }
    }

    // ---------------------------------------------------------------- mercury

    private fun mercuryRoom(at: Float, a: Float, b: Float, into: Boolean): Float {
        val t = if (into) at else at - CLOSE
        val drop = DROP * c
        return if (t < TURN) mix(a, drop, GATHER.at(t, 0f, 480f)) else mix(drop, b, OUT.at(t, TURN + 70, 560f))
    }

    /** The letters run together into a drop, and the other one pours out of it. */
    private fun mercury(canvas: Canvas, height: Float, from: Layer, to: Layer, at: Float, into: Boolean, ink: MarkInk) {
        // On the way back the drop closes over the mark first, where the mark is.
        val t = if (into) at else at - CLOSE
        if (t < 0) {
            val p = at / CLOSE
            for (part in from.parts) if (part.text == null) mark(canvas, part.left, ink.mark, LID * p * p) else whole(canvas, from, part, ink.mark)
            return
        }
        val gathering = t < TURN
        val q = ((t - TURN) / 640).coerceIn(0f, 1f)
        val melt = when {
            gathering -> min(1f, t / TURN * 1.7f)
            q < 0.3f -> 1f
            else -> (1 - (q - 0.3f) / 0.7f).pow(1.8f)
        }
        val color = when {
            gathering && into -> ColorUtils.blendARGB(ink.word, ink.mark, (t / TURN).coerceIn(0f, 1f))
            !gathering && !into -> ColorUtils.blendARGB(ink.mark, ink.word, q)
            else -> ink.mark
        }
        val lid = when {
            !into -> if (gathering) LID else 0f
            gathering -> 0f
            else -> { val o = ((t - TURN - 430) / 520).coerceIn(0f, 1f); LID * if (o < 0.5f) 1 - 2 * o * o else 2 * (1 - o) * (1 - o) }
        }
        val drop = when {
            gathering -> EASE_IN.at(t, 0f, TURN).let { if (it < 0.5f) mix(0f, 0.55f, it * 2) else mix(0.55f, 1.12f, it * 2 - 1) }
            into -> 1 - EASE_IN.at(t, TURN + 70, 160f)
            else -> 1 - EASE_IN.at(t, TURN + 110, 420f)
        }
        val paint: (Canvas, Int) -> Unit = { on, tint ->
            val layer = if (gathering) from else to
            layer.parts.forEachIndexed { i, part ->
                val off = abs(part.mid) / c
                // How much of the way to the middle it is, and how small it gets there.
                val p = if (gathering) GATHER.at(t, if (into) 60 - min(60f, off) else 0f, 460f)
                    else 1 - POUR.at(t, TURN + 70 + if (into) i * 16f else maxOf(0f, 40 - off * 0.6f), 640f)
                val least = if (part.text == null) 1f else if (gathering) 0.5f else 0.4f
                on.save()
                on.translate(-part.mid * p, 0f)
                val s = mix(1f, least, p)
                on.scale(s, s, part.mid, 0f)
                if (part.text == null) mark(on, part.left, tint, lid) else letter(on, layer, part.text, part.left, tint)
                on.restore()
            }
            if (drop > 0) { flat.color = tint; on.drawCircle(0f, 0f, DROP * c / 2 * drop, flat) }
        }
        if (melt <= 0.01f) paint(canvas, color) else goo.draw(canvas, maxOf(from.wide, to.wide) + 16 * c, height, 2.3f * c * melt, melt, color, paint)
    }

    /**
     * Blur, then a hard edge again: what was near runs together. Both by the
     * system's own drawing code: the same loops written here took 30 ms a
     * frame the first time they ran, which is the time everybody sees.
     */
    private class Goo {
        private var shape: Bitmap? = null
        private var out: Bitmap? = null
        private val soft = Paint()
        private val hard = Paint(Paint.FILTER_BITMAP_FLAG)
        private val plain = Paint(Paint.FILTER_BITMAP_FLAG)
        private val at = IntArray(2)

        fun draw(canvas: Canvas, width: Float, height: Float, blur: Float, melt: Float, color: Int, paint: (Canvas, Int) -> Unit) {
            val w = ceil(width).toInt().coerceAtLeast(1)
            val h = ceil(height).toInt().coerceAtLeast(1)
            fun room(b: Bitmap?) = (b?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
                .also { it.eraseColor(0) }
            val shape = room(shape).also { shape = it }
            val out = room(out).also { out = it }
            Canvas(shape).let { it.translate(w / 2f, h / 2f); paint(it, android.graphics.Color.BLACK) }
            // What Android calls the radius, for a blur of this deviation.
            val radius = (blur - 0.5f) / 0.57735f
            soft.maskFilter = if (radius > 0.05f) BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL) else null
            val blurred = shape.extractAlpha(soft, at)
            hard.color = color
            hard.colorFilter = ColorMatrixColorFilter(floatArrayOf(
                1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1 + 15 * melt, -6 * melt * 255))
            Canvas(out).drawBitmap(blurred, at[0].toFloat(), at[1].toFloat(), hard)
            blurred.recycle()
            canvas.drawBitmap(out, -w / 2f, -h / 2f, plain)
        }
    }
    private val goo = Goo()

    // ----------------------------------------------------------------- decode

    /** A signal being read: noise first, then the letters it was. */
    private fun decode(canvas: Canvas, from: Layer, to: Layer, t: Float, into: Boolean, seed: Long, ink: MarkInk) {
        val noise = ColorUtils.blendARGB(ink.word, ink.live, 0.72f)
        fun some(i: Int, beat: Int): String {
            // The same character for as long as the beat lasts, whatever the frame rate.
            val n = (seed + i * 7919L + beat * 104729L) * -0x61c8864680b583ebL
            return NOISE[((n ushr 33) % NOISE.length).toInt()].toString()
        }
        if (t < 300) {
            val p = t / 300
            val letters = from.parts.filter { it.text != null }
            if (!into) mark(canvas, from.parts[0].left, ColorUtils.setAlphaComponent(ink.mark, (255 * (1 - t / 200).coerceIn(0f, 1f)).toInt()))
            letters.forEachIndexed { i, part ->
                if (p * (letters.size + 1) > i) letter(canvas, from, some(i, (p * 7).toInt() + i), part.left, noise)
                else letter(canvas, from, part.text!!, part.left, if (into) ink.word else ink.mark)
            }
            return
        }
        if (into) drawnMark(canvas, to.parts[0].left, DRAWN.at(t, 300f, 900f), ink.mark)
        val p = min(1f, (t - 300) / 760)
        val letters = to.parts.filter { it.text != null }
        letters.forEachIndexed { i, part ->
            val born = (i - 2f) / letters.size * 0.3f
            val read = 0.32f + i.toFloat() / letters.size * 0.62f
            if (p >= read) letter(canvas, to, part.text!!, part.left, if (into) ink.mark else ink.word)
            else if (p >= born) letter(canvas, to, some(i, 100 + (p * 15).toInt() + i * 3), part.left, noise)
        }
    }

    /** The mark drawn as a line, then filled. */
    private fun drawnMark(canvas: Canvas, left: Float, p: Float, color: Int) {
        val line = min(1f, p / 0.72f)
        val fill = ((p - 0.72f) / 0.28f).coerceIn(0f, 1f)
        canvas.save()
        canvas.translate(left, -MARK * c / 2)
        canvas.scale(MARK * c / 16, MARK * c / 16)
        if (fill < 1) {
            drawn.reset()
            outline.getSegment(0f, outline.length * line, drawn, true)
            stroke.color = color
            stroke.strokeWidth = 0.75f * (1 - fill)
            canvas.drawPath(drawn, stroke)
        }
        if (fill > 0) { flat.color = ColorUtils.setAlphaComponent(color, (255 * fill).toInt()); canvas.drawPath(cat, flat) }
        canvas.restore()
    }

    private companion object {
        const val HANDLE = "sabi-karami"
        const val NOISE = "01/\\<>=+{}[]"
        const val MARK = 14f
        const val DROP = 14f
        const val LID = 7.6f        // of the mark's 16 units
        const val GAP = 16f         // dp
        const val RULE = 36f        // dp
        const val CLOSE = 260f      // ms: the drop closing over the mark
        const val TURN = 420f       // ms: one is a drop, and the other starts
        const val OCTICON = "M6.766 11.328c-2.063-.25-3.516-1.734-3.516-3.656 0-.781.281-1.625.75-2.188-.203-.515-.172-1.609.063-2.062.625-.078 1.468.25 1.968.703.594-.187 1.219-.281 1.985-.281.765 0 1.39.094 1.953.265.484-.437 1.344-.765 1.969-.687.218.422.25 1.515.046 2.047.5.593.766 1.39.766 2.203 0 1.922-1.453 3.375-3.547 3.64.531.344.89 1.094.89 1.954v1.625c0 .468.391.734.86.547C13.781 14.359 16 11.53 16 8.03 16 3.61 12.406 0 7.984 0 3.563 0 0 3.61 0 8.031a7.88 7.88 0 0 0 5.172 7.422c.422.156.828-.125.828-.547v-1.25c-.219.094-.5.156-.75.156-1.031 0-1.64-.562-2.078-1.609-.172-.422-.36-.672-.719-.719-.187-.015-.25-.093-.25-.187 0-.188.313-.328.625-.328.453 0 .844.281 1.25.86.313.452.64.655 1.031.655s.641-.14 1-.5c.266-.265.47-.5.657-.656"
    }
}
