package com.sabi.vpn.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sabi.vpn.data.QUICK
import com.sabi.vpn.data.ReachRun
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.theme.Type
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Testing servers, as the desktop's pill in the country list: which servers
 * are alive on this line, over the whole list, signing in to nothing.
 *
 * At rest a quiet outline. Running, a light goes round that outline, as it
 * does round a country's bolt: the same thing is happening, over the whole
 * list. The numbers in it are the progress, and the needle of its gauge turns
 * by how far the run has got. When it ends it ticks, says how many are alive
 * with its border lit all the way, and goes back to being an outline.
 * Holding it says what it is for.
 *
 * Stopping takes two presses: the first turns it into STOP? for two seconds
 * ([StopFace]), the second, while it says so, stops the run. A run is a minute
 * long, and the pill is under the thumb that started it. Until what is in the
 * air has landed it says Stopping, and the light goes on round it in red.
 */
@Composable
fun TestingPill(reach: ReachRun, onRun: () -> Unit, onStop: () -> Unit, onHold: () -> Unit,
                relay: Boolean = false) {
    val running = reach.running && reach.code == QUICK
    val other = reach.running && reach.code != QUICK
    var ticked by remember { mutableStateOf(false) }
    LaunchedEffect(reach.doneAt) {
        if (reach.doneAt > 0L && !running) {
            ticked = true
            delay(2400)
            ticked = false
        }
    }
    var asking by remember { mutableStateOf(false) }
    val stop = remember { StopAsk() }
    val source = remember { MutableInteractionSource() }
    LaunchedEffect(source) {
        source.interactions.collect { if (it is PressInteraction.Press && !asking) stop.at = it.pressPosition }
    }
    // One run of it at a time: asked, then either answered or let go.
    LaunchedEffect(asking, reach.stopping, running) {
        when {
            asking && running && !reach.stopping -> { stop.ask(); asking = false }
            stop.face.value == 0f && stop.under.value == 1f -> {}
            reach.stopping -> stop.answer()
            else -> stop.letGo()
        }
    }
    val haptics = LocalHapticFeedback.current
    val buzz = LocalFeel.current.haptics
    val halting = running && reach.stopping
    // Until it has gone, not only while there is a run: one that stops at once
    // still lets go of it.
    val faced by remember { derivedStateOf { stop.face.value > 0f } }
    val covered by remember { derivedStateOf { stop.face.value >= 1f } }
    val red by animateFloatAsState(if (halting) 1f else 0f, tween(300), label = "red")
    // No narrower while it asks: it is held by its right edge, and a shorter
    // word would pull its left end out from under the thumb.
    // It draws in once Stopping has taken over.
    var wide by remember { mutableStateOf(0) }

    // Forwards in one smooth move per step; back to nothing in one snap.
    val target = if (running) reach.progress else if (ticked) 1f else 0f
    val p by animateFloatAsState(target,
        if (target == 0f) snap() else tween(900, easing = FastOutSlowInEasing), label = "needle")
    val done by animateFloatAsState(if (ticked) 1f else 0f, tween(if (ticked) 120 else 450), label = "done")
    val tick by animateFloatAsState(if (ticked) 1f else 0f, tween(300), label = "tick")
    // With the relay on, the run dials from the server: the pill wears the
    // relay chip's green line, as the card on Home does.
    val relayLine by animateFloatAsState(if (relay) 1f else 0f, tween(420), label = "relayLine")

    val label = when {
        ticked -> "${reach.answered} alive"
        running -> when {
            reach.stopping -> "Stopping…"
            reach.again > 0 -> "Testing ${reach.again} left"
            else -> "Testing ${reach.done}/${reach.total}"
        }
        else -> "Testing servers"
    }
    val ink = lerp(Tone.text, Tone.textMuted, red)
    val shape = CircleShape
    Box(
        Modifier
            .height(36.dp)
            .onSizeChanged { if (!asking && stop.hold.value == 0f) wide = it.width }
            .layout { inner, c ->
                val own = inner.maxIntrinsicWidth(c.maxHeight)
                val w = (own + ((wide - own) * stop.hold.value).roundToInt()).coerceAtLeast(own)
                    .coerceIn(c.minWidth, c.maxWidth)
                val placed = inner.measure(c.copy(minWidth = w, maxWidth = w))
                layout(w, placed.height) { placed.place(0, 0) }
            }
            .alpha(if (other) 0.45f else 1f)
            .ledRing(running && !asking && !covered, done, if (halting) STOP_INK else Tone.ok)
            .clip(shape)
            .border(1.dp + 0.5.dp * relayLine,
                if (asking || faced) STOP_RED.copy(alpha = 0.38f)
                else if (running || ticked) lerp(Tone.ok.copy(alpha = 0.24f), STOP_RED.copy(alpha = 0.38f), red)
                else lerp(Tone.wash.copy(alpha = 0.14f), Tone.teal.copy(alpha = 0.85f), relayLine), shape)
            .press(shape = shape, sink = true, feel = null, source = source, onHold = onHold) {
                when {
                    // Pressed for the run that has just ended by itself: not to start another.
                    !running && asking -> {}
                    !running -> if (!other) onRun()
                    reach.stopping -> {}
                    asking -> {
                        if (buzz) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        onStop()
                        asking = false
                    }
                    else -> {
                        if (buzz) haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                        asking = true
                    }
                }
            }
            .semantics { if (asking) contentDescription = "Stop testing? Press again to stop" },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.padding(start = 11.dp, end = 14.dp).graphicsLayer {
                // Up and away as the word comes in; back up from below when it hands over.
                alpha = stop.under.value
                translationY = (if (stop.mark.value > 0f) 11.dp else (-11).dp).toPx() * (1f - stop.under.value)
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Gauge(p, tick, tint = lerp(Tone.teal, STOP_INK, red))
            Spacer(Modifier.width(7.dp))
            Text(label, style = Type.strong.copy(fontSize = 12.5.sp, color = ink), maxLines = 1)
        }
        if (asking || faced) StopFace(stop, Modifier.matchParentSize())
    }
}

private fun lerp(a: Color, b: Color, t: Float) = Color(
    a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t,
    a.blue + (b.blue - a.blue) * t, a.alpha + (b.alpha - a.alpha) * t)

/**
 * The dial and its needle, drawn on the same 24-unit grid as the desktop's
 * icon: an arc centred on (12, 14), radius 10, from the lower left over the
 * top to the lower right, and a needle from the centre. At nothing the needle
 * lies along the lower left end of the arc; at everything, the lower right.
 * [tick] draws a check over it as the dial goes.
 */
@Composable
private fun Gauge(progress: Float, tick: Float, tint: Color) {
    Canvas(Modifier.size(17.dp)) {
        val s = size.width / 24f
        val stroke = Stroke(2f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val dial = 1f - tick
        if (dial > 0f) {
            drawArc(tint.copy(alpha = dial), 150f, 240f, false,
                Offset(2f * s, 4f * s), Size(20f * s, 20f * s), style = stroke)
            val a = Math.toRadians((150.0 + 240.0 * progress.coerceIn(0f, 1f)))
            val centre = Offset(12f * s, 14f * s)
            val len = 5.66f * s
            drawLine(tint.copy(alpha = dial), centre,
                Offset(centre.x + len * cos(a).toFloat(), centre.y + len * sin(a).toFloat()),
                strokeWidth = 2f * s, cap = StrokeCap.Round)
        }
        if (tick > 0f) {
            val check = Path().apply {
                moveTo(20f * s, 6f * s); lineTo(9f * s, 17f * s); lineTo(4f * s, 12f * s)
            }
            drawPath(check, tint.copy(alpha = tick), style = stroke)
        }
    }
}
