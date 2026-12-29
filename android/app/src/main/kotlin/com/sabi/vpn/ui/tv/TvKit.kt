package com.sabi.vpn.ui.tv

import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sabi.vpn.R
import com.sabi.vpn.ui.FitText
import com.sabi.vpn.ui.Glyph
import com.sabi.vpn.ui.theme.Mono
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.theme.Type

/*
 * What the television's screens are made of. The window is 960 by 540 dp on
 * every set, looked at from across a room and moved through with four arrows:
 * so nothing under 14 sp, and always one thing that is plainly the one
 * the remote is on.
 */

/** How far in from the edge anything that matters stays: old sets cut the rest off. */
val TV_SIDE = 48.dp
val TV_TOP = 27.dp

/**
 * What the remote is on is the one thing lit: warm white, as the sun on the
 * land behind it, with dark words on it. Nothing else on a page is filled so.
 */
internal val LIT get() = if (Tone.light) Color(0xFF17181C) else Color(0xFFF3F1EC)
internal val ON_LIT get() = if (Tone.light) Color.White else Color(0xFF111214)

/**
 * Archivo, for names large enough to read from the door. One weight cut from
 * the variable font, for the reason [com.sabi.vpn.ui.theme.Sans] gives.
 */
internal val Display = FontFamily(Font(R.font.archivo_600, FontWeight.W600))

/** The type a size up from the phone's, for the distance. */
object TvType {
    /** A country's name, or the one line a page is about. */
    fun display(size: Int) = Type.title.copy(fontFamily = Display, fontWeight = FontWeight.W600, fontSize = size.sp,
        lineHeight = (size * 1.04f).sp, letterSpacing = (-size * 0.03f).sp)
    val name get() = Type.rowName.copy(fontSize = 18.sp, lineHeight = 23.sp)
    val note get() = Type.rowNote.copy(fontSize = 15.sp, lineHeight = 20.sp, color = Tone.textMuted)
    val body get() = Type.body.copy(fontSize = 17.sp, lineHeight = 25.sp)
    val mono get() = Type.mono.copy(fontSize = 16.sp, color = Tone.textMuted)
    val big get() = display(34).copy(lineHeight = 39.sp, letterSpacing = (-0.8).sp)
}

/**
 * Which way the remote last went: 1 down, -1 up, 0 sideways. Kept by the
 * window's outermost box ([followRemote]), for [TvRow] to come in from.
 */
private var lastMove = 0

fun Modifier.followRemote() = onPreviewKeyEvent { e ->
    if (e.type == KeyEventType.KeyDown) when (e.key) {
        Key.DirectionDown -> lastMove = 1
        Key.DirectionUp -> lastMove = -1
        Key.DirectionLeft, Key.DirectionRight -> lastMove = 0
    }
    false
}

/**
 * Something the remote can stand on: a ring round it while it does, [out]
 * beyond its edge (none for what lights up instead, [ring] off), and pressed with OK. Not [enabled], it can still be stood
 * on and only does nothing: what cannot be focused throws the remote off the
 * moment it goes off under it, and there is no finger to put it back.
 */
fun Modifier.remote(shape: Shape, enabled: Boolean = true, out: Dp = 0.dp, ring: Boolean = true,
                    onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    // Not from [source]: that only passes news on, and a button given the focus
    // as its screen opens had it before anything was listening. It stood there
    // focused, without its ring.
    var focused by remember { mutableStateOf(false) }
    val pressed by source.collectIsPressedAsState()
    val on by animateFloatAsState(if (focused) 1f else 0f, tween(130), label = "on")
    val down by animateFloatAsState(if (pressed) 1f else 0f, tween(90), label = "down")
    this
        .graphicsLayer {
            // A row as wide as its list would leave the list's edges.
            val k = 1f + (if (!ring) 0.045f * on else if (out > 0.dp) 0.025f * on else 0f) - 0.02f * down
            scaleX = k
            scaleY = k
        }
        .drawWithContent {
            drawContent()
            if (ring && on > 0.01f) {
                val w = 2.5.dp.toPx()
                val g = out.toPx() - if (out > 0.dp) 0f else w / 2
                translate(-g, -g) {
                    drawOutline(shape.createOutline(Size(size.width + 2 * g, size.height + 2 * g), layoutDirection, this),
                        LIT.copy(alpha = on), style = Stroke(w))
                }
            }
        }
        .onFocusChanged { focused = it.isFocused }
        .clickable(source, indication = null) { if (enabled) onClick() }
        .semantics { if (!enabled) disabled() }
}

internal val GLIDE = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

/** Whether the remote is on it, for what draws that itself, and how far its light has come up. */
private class Under(val at: Modifier, val light: Float)

@Composable
private fun under(): Under {
    var on by remember { mutableStateOf(false) }
    val light by animateFloatAsState(if (on) 1f else 0f, tween(130), label = "light")
    return Under(Modifier.onFocusChanged { on = it.isFocused }, light)
}

/** [strong] is the one a page is for. It is told by being a shade lighter while the remote is elsewhere. */
@Composable
fun TvButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier, strong: Boolean = false,
    enabled: Boolean = true, height: Dp = 52.dp,
    /** How far along it is, drawn as a fill behind the words. */
    progress: Float? = null,
) {
    val shape = RoundedCornerShape(8.dp)
    val u = under()
    Box(
        modifier.height(height).then(u.at).remote(shape, enabled, ring = false, onClick = onClick).clip(shape)
            // The page under it first: what is behind a button is a picture as often as not.
            .background(Tone.bg.copy(alpha = 0.88f))
            .background(lerp(Tone.wash.copy(alpha = if (strong) 0.17f else 0.1f), LIT, u.light))
            .drawWithContent {
                progress?.let { drawRect(Tone.teal.copy(alpha = 0.22f + 0.33f * u.light),
                    size = Size(size.width * it.coerceIn(0f, 1f), size.height)) }
                drawContent()
            }
            // Not alpha(): that leaves the chain at 1, and the fill behind was lost with it.
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .padding(horizontal = if (height < 48.dp) 14.dp else 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(text, style = Type.button.copy(fontSize = 17.sp, fontWeight = FontWeight.W600,
            color = lerp(Tone.text, ON_LIT, u.light)), maxLines = 1, softWrap = false,
            autoSize = FitText(17.sp, floor = 13.dp))
    }
}

/** Words that can be pressed, where a button would weigh too much. */
@Composable
fun TvWord(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Tone.textMuted,
           size: TextUnit = 16.sp) {
    val shape = RoundedCornerShape(8.dp)
    val u = under()
    Text(text, style = Type.button.copy(fontSize = size, color = lerp(color, ON_LIT, u.light)), maxLines = 1,
        modifier = modifier.then(u.at).remote(shape, ring = false, onClick = onClick).clip(shape)
            .background(LIT.copy(alpha = u.light)).padding(horizontal = 12.dp, vertical = 8.dp))
}

/** A row of a list: a name, a line under it, and what is at its end. */
@Composable
fun TvRow(
    title: String, modifier: Modifier = Modifier, note: String = "", icon: ImageVector? = null,
    iconTint: Color = Tone.textMuted, lit: Boolean = false, enabled: Boolean = true,
    end: @Composable RowScope.() -> Unit = {}, onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(13.dp)
    var on by remember { mutableStateOf(false) }
    // The light comes in from the row the remote was on and leaves towards
    // the one it goes to: https://www.osmo.supply/resource/directional-list-hover
    val at = remember { Animatable(1f) }
    LaunchedEffect(on) {
        if (on) {
            at.snapTo(-lastMove.toFloat())
            at.animateTo(0f, tween(500, easing = GLIDE))
        } else if (at.value != 1f || at.isRunning) {
            if (lastMove == 0) at.snapTo(1f) else at.animateTo(lastMove.toFloat(), tween(500, easing = GLIDE))
        }
    }
    Row(
        modifier.fillMaxWidth().heightIn(min = 50.dp).onFocusChanged { on = it.isFocused }
            .remote(shape, enabled, onClick = onClick).clip(shape)
            .background(if (lit) Tone.wash.copy(alpha = 0.06f) else Color.Transparent)
            .drawBehind {
                if (at.value > -1f && at.value < 1f)
                    drawRect(Tone.wash.copy(alpha = 0.09f), topLeft = Offset(0f, at.value * size.height))
            }
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(21.dp), tint = iconTint)
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = TvType.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (note.isNotEmpty()) Text(note, style = TvType.note, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        end()
    }
}

/** A row that is on or off. The whole row is what is pressed. */
@Composable
fun TvSwitch(title: String, note: String, on: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true,
             onChange: (Boolean) -> Unit) {
    TvRow(title, modifier, note, enabled = enabled, end = {
        val x by animateFloatAsState(if (on) 1f else 0f, tween(180), label = "switch")
        Box(Modifier.size(48.dp, 28.dp).clip(CircleShape)
            .background(if (on) Tone.teal else Tone.wash.copy(alpha = 0.15f)).padding(4.dp)) {
            Box(Modifier.offset(x = 20.dp * x).size(20.dp).clip(CircleShape)
                .background(if (on) Tone.tealInk else Color(0xFFC9CCD2)))
        }
    }) { onChange(!on) }
}

/** A row with a number on it: left and right change it, and so does OK, upwards. */
@Composable
fun TvStep(title: String, note: String, value: String, modifier: Modifier = Modifier, enabled: Boolean = true,
           onStep: (Int) -> Unit) {
    TvRow(title, modifier.onPreviewKeyEvent { e ->
        val by = when (e.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> return@onPreviewKeyEvent false }
        if (enabled && e.type == KeyEventType.KeyDown) onStep(by)
        true
    }, note, enabled = enabled, end = {
        Icon(Glyph.chevLeft, null, Modifier.size(18.dp), tint = Tone.textMuted)
        Text(value, style = TvType.mono.copy(color = Tone.text, textAlign = TextAlign.Center),
            modifier = Modifier.widthIn(min = 52.dp).padding(horizontal = 4.dp))
        Icon(Glyph.chevRight, null, Modifier.size(18.dp), tint = Tone.textMuted)
    }) { onStep(1) }
}

/** One field, typed into with the television's own keyboard. */
@Composable
fun TvField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier,
            secret: Boolean = false, mono: Boolean = false, last: Boolean = true, digits: Boolean = false,
            onDone: () -> Unit = {}) {
    var on by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keys = LocalSoftwareKeyboardController.current
    val shape = RoundedCornerShape(13.dp)
    val style: TextStyle = Type.body.copy(fontSize = 17.sp, color = Tone.text, fontFamily = if (mono) Mono else Type.body.fontFamily)
    Box(
        modifier.fillMaxWidth().height(50.dp).clip(shape).background(Tone.card2)
            .border(if (on) 2.5.dp else 1.dp, if (on) LIT else Tone.wash.copy(alpha = 0.12f), shape)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) Text(hint, style = style.copy(color = Tone.textOff), maxLines = 1)
        BasicTextField(value, onChange, singleLine = true, textStyle = style, cursorBrush = SolidColor(Tone.ok),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false,
                keyboardType = if (secret) KeyboardType.Password else if (digits) KeyboardType.Number else KeyboardType.Text,
                imeAction = if (last) ImeAction.Done else ImeAction.Next),
            keyboardActions = if (last) KeyboardActions(onDone = { defaultKeyboardAction(ImeAction.Done); onDone() })
                else KeyboardActions.Default,
            // The field keeps up and down for its cursor, and OK for nothing: with the
            // keyboard put away, a remote could not leave it or bring that back.
            modifier = Modifier.fillMaxWidth().onFocusChanged { on = it.isFocused }.onPreviewKeyEvent { e ->
                val go = when (e.key) {
                    Key.DirectionDown -> FocusDirection.Down
                    Key.DirectionUp -> FocusDirection.Up
                    Key.DirectionCenter -> null
                    else -> return@onPreviewKeyEvent false
                }
                if (e.type == KeyEventType.KeyDown) if (go != null) focus.moveFocus(go) else keys?.show()
                true
            })
    }
}

/** A line said back: what happened, or why it did not. */
@Composable
fun TvSaid(text: String, bad: Boolean = false, modifier: Modifier = Modifier) {
    if (text.isNotEmpty()) Text(text, style = TvType.note.copy(color = if (bad) Tone.fail else Tone.textMuted),
        modifier = modifier.padding(horizontal = 14.dp, vertical = 8.dp))
}

@Composable
fun TvButtons(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) =
    Row(modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(18.dp), content = content)
