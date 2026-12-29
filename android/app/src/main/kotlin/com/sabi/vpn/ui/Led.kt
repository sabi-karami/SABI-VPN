package com.sabi.vpn.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sabi.vpn.ui.theme.Tone
import kotlinx.coroutines.flow.collectLatest

/*
 * The desktop's LED icons (.led in app.css): a control lights along its own
 * line, with nothing painted behind it. There it answers the pointer; here it
 * answers the finger. While what it started is running, a short light goes
 * round the line instead.
 */

/** An icon's outline, measured once: each contour drawn from its own start. */
private class LedLine(paths: List<String>) {
    val contours = paths.map { d ->
        val m = PathMeasure()
        m.setPath(PathParser().parsePathString(d).toPath(), false)
        m to m.length
    }
}

private val BOLT = LedLine(listOf(Glyph.BOLT_LINE))
private val STAR = LedLine(listOf(Glyph.STAR_LINE))
// Four arms rather than two bars, so the plus lights outward from its middle.
private val PLUS = LedLine(listOf("M12 12h7", "M12 12h-7", "M12 12v7", "M12 12v-7"))
private val MINUS = LedLine(listOf("M12 12h7", "M12 12h-7"))
private val CHEV = LedLine(listOf("m6 9 6 6 6-6"))

enum class Led { BOLT, STAR, PLUS, MINUS, CHEVRON }

private fun lineOf(led: Led) = when (led) {
    Led.BOLT -> BOLT
    Led.STAR -> STAR
    Led.PLUS -> PLUS
    Led.MINUS -> MINUS
    Led.CHEVRON -> CHEV
}

/** The part of a closed line from [from], [length] of it long (both 0..1), over its join if it has to. */
private fun PathMeasure.piece(total: Float, from: Float, length: Float, out: Path) {
    out.reset()
    val a = from * total
    val b = a + length * total
    getSegment(a, minOf(b, total), out, true)
    if (b > total) getSegment(0f, b - total, out, true)
}

/** A lit line: the line itself, over two wider and fainter ones that stand in for its halo. */
private fun DrawScope.lit(path: Path, color: Color, width: Float, alpha: Float) {
    if (!Tone.light) {
        for ((w, a) in HALO) drawPath(path, color.copy(alpha = a * alpha),
            style = Stroke(width * w, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    drawPath(path, color.copy(alpha = alpha),
        style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private val HALO = listOf(4.2f to 0.08f, 2.5f to 0.18f)

/** How long the light takes round an icon, and round Testing servers' border. */
private const val LAP_MS = 1150
private const val RING_LAP_MS = 2200

/**
 * An icon that is its own light. A press runs along the line and lights it,
 * and it dims slower than it came on; [running], a third of the line goes
 * round and round. The light is only animated while there is one, so a list
 * of ninety rows at rest redraws nothing.
 */
@Composable
fun LedButton(
    icon: ImageVector, led: Led, label: String, onClick: () -> Unit,
    color: Color = Tone.ok, tint: Color = Tone.textOff, running: Boolean = false,
    width: Dp = 38.dp, height: Dp = 44.dp,
) {
    val source = remember { MutableInteractionSource() }
    val run = remember { Animatable(0f) }
    val glow = remember { Animatable(0f) }
    LaunchedEffect(source) {
        source.interactions.collectLatest {
            when (it) {
                is PressInteraction.Press -> {
                    run.snapTo(0f)
                    glow.snapTo(1f)
                    run.animateTo(1f, tween(300, easing = FastOutSlowInEasing))
                }
                // A tap is shorter than the run along the line: that finishes first.
                is PressInteraction.Release -> {
                    run.animateTo(1f, tween((300 * (1f - run.value)).toInt(), easing = LinearOutSlowInEasing))
                    glow.animateTo(0f, tween(520))
                }
                is PressInteraction.Cancel -> glow.animateTo(0f, tween(200))
            }
        }
    }
    val lap = if (running) rememberInfiniteTransition(label = "led").animateFloat(0f, 1f,
        infiniteRepeatable(tween(LAP_MS, easing = LinearEasing)), label = "lap") else null
    val piece = remember { Path() }
    Box(
        Modifier.size(width, height)
            .press(shape = RoundedCornerShape(12.dp), sink = true, wash = false, source = source, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(18.dp).drawWithContent {
            drawContent()
            val s = size.width / 24f
            withTransform({ scale(s, s, androidx.compose.ui.geometry.Offset.Zero) }) {
                for ((m, total) in lineOf(led).contours) {
                    if (lap != null) {
                        m.piece(total, lap.value, 0.3f, piece)
                        lit(piece, color, 2f, 1f)
                    } else if (glow.value > 0.01f) {
                        m.piece(total, 0f, run.value, piece)
                        lit(piece, color, 2f, glow.value)
                    }
                }
            }
        }, tint = tint)
    }
}

/**
 * The same light on a pill's border: going round it while [running], lit all
 * the way for as long as [full] says. Drawn outside the pill's own clip.
 */
@Composable
fun Modifier.ledRing(running: Boolean, full: Float, color: Color = Tone.ok): Modifier {
    val lap = if (running) rememberInfiniteTransition(label = "ring").animateFloat(0f, 1f,
        infiniteRepeatable(tween(RING_LAP_MS, easing = LinearEasing)), label = "ringLap") else null
    val piece = remember { Path() }
    val measure = remember { PathMeasure() }
    val sized = remember { arrayOf(Size.Zero) }
    if (lap == null && full <= 0.01f) return this
    return drawWithContent {
        drawContent()
        val w = 1.5.dp.toPx()
        if (sized[0] != size) {
            sized[0] = size
            measure.setPath(Path().apply {
                addRoundRect(RoundRect(w / 2, w / 2, size.width - w / 2, size.height - w / 2,
                    CornerRadius((size.height - w) / 2)))
            }, true)
        }
        if (lap != null) {
            measure.piece(measure.length, lap.value, 0.24f, piece)
            lit(piece, color, w, 1f)
        } else {
            measure.piece(measure.length, 0f, 1f, piece)
            lit(piece, color, w, full)
        }
    }
}
