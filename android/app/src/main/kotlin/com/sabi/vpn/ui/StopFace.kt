package com.sabi.vpn.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.theme.Type
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max

/*
 * STOP?, the desktop's .qstop: what Testing servers shows between the first
 * press and the second. The red opens from under the finger, the dial gives
 * way to a stop's square, and the red then runs out, right to left, over
 * exactly the time there is to press again. How long is left is the thing to
 * know here, so it is what moves.
 */

internal val STOP_RED get() = if (Tone.light) Color(0xFFD3213C) else Color(0xFFE02440)
internal val STOP_INK get() = if (Tone.light) Color(0xFFC01C36) else Color(0xFFFF6B7D)
private val STOP_BED get() = if (Tone.light) Color(0xFFFDE8EB) else Color(0xFF21080E)

/** How long the pill asks before it goes back to counting. */
internal const val STOP_ASK_MS = 2000
private const val OPEN_MS = 300

private val OUT = CubicBezierEasing(.22f, 1f, .36f, 1f)
private val SPRUNG = CubicBezierEasing(.34f, 1.56f, .64f, 1f)

@Stable
internal class StopAsk {
    /** How far the red has opened from [at]; the pill's middle when a key pressed it. */
    val open = Animatable(0f)
    var at = Offset.Unspecified
    /** How much of the red is left. */
    val left = Animatable(0f)
    /** The square and the word coming in, and going out once it has been answered. */
    val square = Animatable(0f)
    val word = Animatable(0f)
    val away = Animatable(0f)
    /** The question mark, dropping when the question is answered. */
    val mark = Animatable(0f)
    /** The whole face over the pill, and the pill's own words under it (1 there, 0 out of the way). */
    val face = Animatable(0f)
    val under = Animatable(1f)
    /** How much of the width it was asked at is kept. */
    val hold = Animatable(0f)

    /** The first press. Returns when the time to press again has run out. */
    suspend fun ask() = coroutineScope {
        for (a in listOf(open, square, word, away, mark)) a.snapTo(0f)
        left.snapTo(1f)
        face.snapTo(1f)
        hold.snapTo(1f)
        launch { open.animateTo(1f, tween(OPEN_MS, easing = OUT)) }
        launch { under.animateTo(0f, tween(200, easing = OUT)) }
        launch { square.animateTo(1f, tween(340, 40, SPRUNG)) }
        launch { word.animateTo(1f, tween(300, 40, OUT)) }
        launch { left.animateTo(0f, tween(STOP_ASK_MS - OPEN_MS, OPEN_MS, LinearEasing)) }
        // Timed, not left to the drain: with the phone's animations off that is
        // over at once, and there would be no time to press again. Slowed down,
        // the time goes with it.
        val pace = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
        delay((STOP_ASK_MS * max(1f, pace)).toLong())
    }

    /** Nobody pressed again: it lets go, and the count comes back down into its place. */
    suspend fun letGo() = coroutineScope {
        launch { face.animateTo(0f, tween(260)) }
        launch { hold.animateTo(0f, tween(260, easing = OUT)) }
        launch { under.animateTo(1f, tween(260, easing = OUT)) }
    }

    /** The second press: the red comes back over what had run out, then hands over to Stopping. */
    suspend fun answer() = coroutineScope {
        launch { open.snapTo(1f); left.animateTo(1f, tween(180, easing = OUT)) }
        launch { square.animateTo(1f, tween(80)) }
        launch { word.animateTo(1f, tween(80)) }
        launch { mark.animateTo(1f, tween(200, easing = FastOutLinearInEasing)) }
        launch { away.animateTo(1f, tween(160, 240, FastOutLinearInEasing)) }
        launch { face.animateTo(0f, tween(230, 290)) }
        launch { hold.animateTo(0f, tween(280, 240, OUT)) }
        launch { under.snapTo(0f); under.animateTo(1f, tween(300, 400, OUT)) }
    }
}

/** The face, over a pill of its size. Nothing is composed until it has been asked for. */
@Composable
internal fun StopFace(s: StopAsk, modifier: Modifier) {
    val path = androidx.compose.runtime.remember { Path() }
    Box(modifier.graphicsLayer { alpha = s.face.value }.drawWithContent {
        if (s.open.value >= 1f) { drawContent(); return@drawWithContent }
        val c = if (s.at.isSpecified) s.at else Offset(size.width / 2, size.height / 2)
        val r = hypot(max(c.x, size.width - c.x), size.height) * s.open.value
        path.reset()
        path.addOval(Rect(c, r))
        clipPath(path) { this@drawWithContent.drawContent() }
    }) {
        Half(s, STOP_INK, STOP_BED, Modifier.border(1.dp, STOP_RED.copy(alpha = 0.75f), CircleShape))
        // The same face lit, cut where the red has run out: the letters turn
        // from white to red as its edge goes past them.
        Half(s, Color.White, STOP_RED, Modifier.drawWithContent {
            clipRect(right = size.width * s.left.value) { this@drawWithContent.drawContent() }
        })
    }
}

@Composable
private fun Half(s: StopAsk, ink: Color, bed: Color, modifier: Modifier) {
    Box(modifier.fillMaxSize().clip(CircleShape).background(bed), contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.graphicsLayer {
                val k = 0.4f + 0.6f * s.square.value
                scaleX = k; scaleY = k
                rotationZ = -90f * (1f - s.square.value)
                translationY = -12.dp.toPx() * s.away.value
                alpha = (s.square.value * 3f).coerceIn(0f, 1f) * (1f - s.away.value)
            }.size(10.dp).clip(RoundedCornerShape(2.5.dp)).background(ink))
            Spacer(Modifier.width(8.dp))
            Row(Modifier.graphicsLayer {
                translationY = 14.dp.toPx() * (1f - s.word.value) - 12.dp.toPx() * s.away.value
                alpha = s.word.value * (1f - s.away.value)
            }) {
                val bold = Type.strong.copy(fontSize = 14.sp, fontWeight = FontWeight.W700, letterSpacing = 1.sp, color = ink)
                Text("STOP", style = bold, maxLines = 1)
                Text("?", style = bold, maxLines = 1, modifier = Modifier.graphicsLayer {
                    translationY = 10.dp.toPx() * s.mark.value
                    rotationZ = 24f * s.mark.value
                    alpha = 1f - s.mark.value
                })
            }
        }
    }
}
