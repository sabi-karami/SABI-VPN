package com.sabi.vpn.ui.tv

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sabi.vpn.ShareGuest
import com.sabi.vpn.ShareGuests
import com.sabi.vpn.data.Mode
import com.sabi.vpn.data.SabiVpnCore
import com.sabi.vpn.data.Said
import com.sabi.vpn.ui.ShareHow
import com.sabi.vpn.ui.ShareRow
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.theme.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Questions put away with Back, not answered: they stay on the page, and OK there brings one up again. */
private val later = mutableStateOf(emptySet<String>())

/**
 * The TV's connection for the rest of the house. What has to be typed on the
 * other device is read off this screen from the sofa, so that is what is large.
 */
@Composable
internal fun SharePage(core: SabiVpnCore) {
    val scope = rememberCoroutineScope()
    val conn by core.conn.collectAsStateWithLifecycle()
    val on by core.lanShare.collectAsStateWithLifecycle()
    val port by core.lanSharePort.collectAsStateWithLifecycle()
    val lan by core.lanState.collectAsStateWithLifecycle()
    val asking by ShareGuests.asking.collectAsStateWithLifecycle()
    var said by remember { mutableStateOf<Said?>(null) }
    LaunchedEffect(Unit) { while (isActive) { core.refreshLanShare(); delay(2500) } }

    TvSwitch("Let other devices use it", "phones and laptops on the same Wi-Fi, through this TV", on) { v ->
        scope.launch { said = core.setLanShare(v).takeIf { !it.ok } }
    }
    val address = lan.addrs.firstOrNull().orEmpty()
    TvSaid(said?.text ?: when {
        address.isEmpty() -> "This TV is on no network, so nothing can reach it."
        !on -> "SABI-VPN asks you about each new device. Until you allow it, it gets nothing."
        conn.mode != Mode.ON -> "Other devices get through once SABI-VPN is connected."
        !lan.on -> "Starting…"
        lan.using == 1 -> "1 device is using it."
        lan.using > 1 -> "${lan.using} devices are using it."
        else -> "Ready. Enter these two on the other device."
    }, bad = said != null || address.isEmpty())

    val large = Type.mono.copy(fontSize = 33.sp, lineHeight = 42.sp, color = if (on) Tone.text else Tone.textMuted)
    Row(Modifier.padding(start = 14.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
        Column {
            Text("Address", style = TvType.note)
            Text(address.ifEmpty { "none" }, style = large, maxLines = 1)
        }
        Column {
            Text("Port", style = TvType.note)
            Text("$port", style = large, maxLines = 1)
        }
    }
    if (lan.addrs.size > 1) TvSaid("or ${lan.addrs.drop(1).joinToString(", ")}, on this TV's other network")

    // Which row of a device the remote is on. One can go while it is, and the
    // remote would be left on nothing.
    var here by remember { mutableStateOf<String?>(null) }
    val away = Modifier.onFocusChanged { if (it.isFocused) here = null }
    val below = remember { FocusRequester() }
    fun leave() { try { below.requestFocus() } catch (e: Exception) { } }

    var how by rememberSaveable { mutableStateOf(ShareHow.IPHONE) }
    Spacer(Modifier.height(14.dp))
    TvStep("Where to enter them", "left and right for another device", how.label, away) { by ->
        how = ShareHow.entries[(how.ordinal + by).mod(ShareHow.entries.size)]
    }
    Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 14.dp)) {
        Text(buildAnnotatedString {
            for ((i, step) in how.path.withIndex()) {
                if (i > 0) withStyle(SpanStyle(color = Tone.textOff)) { append("  ›  ") }
                // A step breaks before its arrow and never inside itself.
                append(step.replace(' ', '\u00a0'))
            }
        }, style = TvType.body.copy(color = Tone.text))
        Spacer(Modifier.height(8.dp))
        for (row in how.rows) Row(Modifier.padding(vertical = 2.dp)) {
            Text(row.label, style = TvType.note, modifier = Modifier.width(280.dp))
            Text(when (row.holds) {
                ShareRow.Holds.ADDRESS -> address.ifEmpty { "none" }
                ShareRow.Holds.PORT -> "$port"
                ShareRow.Holds.SAID -> row.text
            }, style = if (row.holds == ShareRow.Holds.SAID) TvType.note.copy(color = Tone.text)
                else TvType.mono.copy(color = Tone.text))
        }
        Text(how.then, style = TvType.note, modifier = Modifier.padding(top = 8.dp))
    }

    // Waiting first, then who is in, then who was turned away. One list, so
    // that a device answered under the remote keeps its row.
    val rows = asking + lan.guests.filter { g -> asking.none { it.id == g.id } }
    LaunchedEffect(rows) { if (here != null && rows.none { it.id == here }) { here = null; leave() } }
    Text("Devices", style = TvType.name, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
    if (rows.isEmpty()) TvSaid("None yet. The first time a device connects, SABI-VPN asks you about it here.")
    for (g in rows) key(g.id) {
        val waits = asking.any { it.id == g.id }
        TvRow(g.called, Modifier.onFocusChanged { if (it.isFocused) here = g.id }, note = "${g.ip} · " + when {
            waits -> "wants in"
            !g.ok -> "turned away"
            g.now -> "using it"
            else -> "allowed"
        }, end = {
            Text(if (waits) "Answer" else if (g.ok) "Remove" else "Allow",
                style = TvType.note.copy(color = if (waits) Tone.mint else Tone.textMuted))
        }) {
            when {
                waits -> later.value -= g.id
                g.ok -> { leave(); core.forgetGuest(g.id) }
                else -> core.answerGuest(g.id, true)
            }
        }
    }
    TvStep("Port", "change it only if something else here uses this one", "$port", away.focusRequester(below)) {
        said = null
        core.stepLanSharePort(it)
    }
}

/**
 * A device wants in, asked over whatever page is open. Drawn as the quick
 * panel is. The address stands out: the kind is only what the device says.
 */
@Composable
internal fun TvGuest(core: SabiVpnCore) {
    val asking by ShareGuests.asking.collectAsStateWithLifecycle()
    LaunchedEffect(asking) { later.value = later.value intersect asking.map { it.id }.toSet() }
    val g = asking.firstOrNull { it.id !in later.value } ?: return
    Dialog({ later.value += g.id }, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        key(g.id) { GuestPanel(g) { core.answerGuest(g.id, it) } }
    }
}

@Composable
private fun GuestPanel(g: ShareGuest, onAnswer: (Boolean) -> Unit) {
    // It comes by itself: a press meant for the page under it must not answer.
    val since = remember { SystemClock.uptimeMillis() }
    val say = { ok: Boolean -> if (SystemClock.uptimeMillis() - since > 700) onAnswer(ok) }
    val no = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    val rise = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        input.requestInputMode(InputMode.Keyboard)
        try { no.requestFocus() } catch (e: Exception) { }
        rise.animateTo(0f, tween(420, easing = GLIDE))
    }
    val shape = RoundedCornerShape(16.dp)
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.35f),
        1f to Color.Black.copy(alpha = 0.8f)))) {
        Column(Modifier.align(Alignment.BottomStart).padding(start = TV_SIDE, bottom = TV_TOP + 6.dp)
            .graphicsLayer { translationY = 40.dp.toPx() * rise.value; alpha = 1f - rise.value }
            .width(560.dp).clip(shape).background(Tone.bg).border(1.dp, Tone.wash.copy(alpha = 0.1f), shape)
            .padding(horizontal = 28.dp, vertical = 24.dp)) {
            Text("Let this device in?", style = TvType.big)
            Row(Modifier.padding(top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(g.ip, style = Type.mono.copy(fontSize = 26.sp, color = Tone.text), maxLines = 1)
                if (g.kind.isNotEmpty()) Text(g.called, style = TvType.body, modifier = Modifier.padding(start = 18.dp))
            }
            Text("It is on your network and wants to use this connection. Allow it only if it is yours or you " +
                "know whose it is.", style = TvType.note, modifier = Modifier.padding(top = 10.dp))
            TvButtons(Modifier.padding(top = 12.dp)) {
                TvButton("Don't allow", { say(false) }, Modifier.width(160.dp).focusRequester(no))
                TvButton("Allow", { say(true) }, Modifier.width(160.dp), strong = true)
            }
        }
    }
}
