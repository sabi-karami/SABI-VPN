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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sabi.vpn.data.Mode
import com.sabi.vpn.data.SabiVpnCore
import com.sabi.vpn.data.Star
import com.sabi.vpn.data.Way
import com.sabi.vpn.ui.FitText
import com.sabi.vpn.ui.LandShape
import com.sabi.vpn.ui.countryName
import com.sabi.vpn.ui.countryOfPick
import com.sabi.vpn.ui.hintOf
import com.sabi.vpn.ui.retrySaid
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.theme.Type
import com.sabi.vpn.ui.turnedAwayUntil
import kotlinx.coroutines.delay

/** How long the panel stays once it has connected and nobody is pressing anything. */
private const val LINGER = 4000L

/**
 * The quick panel: the home screen, small, over whatever the television was
 * showing. It leaves by itself once a connection it made is up;
 * [began]: opening it is what made one.
 */
@Composable
fun TvQuick(core: SabiVpnCore, began: Boolean, onConnect: (String) -> Unit, onWindow: () -> Unit, onClose: () -> Unit) {
    val conn by core.conn.collectAsStateWithLifecycle()
    val picked by core.picked.collectAsStateWithLifecycle()
    val favourites by core.favourites.collectAsStateWithLifecycle()
    val stars by produceState(emptyList<Star>(), favourites, picked) { value = core.stars() }
    val server by rememberServer(core, picked, conn)
    val land by rememberLand(countryOfPick(picked).lowercase())
    val city = server?.city.orEmpty()
    val mode = conn.mode
    val code = countryOfPick(picked).lowercase()

    val until = if (mode == Mode.FAIL) turnedAwayUntil(conn.failure.orEmpty()) else 0
    // Why it failed, which needs more room than where the server is.
    val why = if (mode == Mode.FAIL && until == 0L) hintOf(conn, Way.PROVIDER, null, false, true, 1, 1, true, picked,
        emptyMap(), null).first else ""

    val input = LocalInputModeManager.current
    val go = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        input.requestInputMode(InputMode.Keyboard)
        try { go.requestFocus() } catch (e: Exception) { }
    }

    // Cancel becomes Disconnect under the remote: a press meant for the first
    // must not land on the second.
    var turned by remember { mutableStateOf(0L) }
    LaunchedEffect(mode) { turned = SystemClock.uptimeMillis() }

    // Connected from here, and nothing pressed since: there is no more to do.
    var ours by remember { mutableStateOf(began) }
    var presses by remember { mutableIntStateOf(0) }
    val start = { to: String -> ours = true; onConnect(to) }
    LaunchedEffect(mode, presses) {
        if (mode == Mode.ON && ours) {
            delay(LINGER)
            onClose()
        }
    }

    val rise = remember { Animatable(1f) }
    LaunchedEffect(Unit) { rise.animateTo(0f, tween(420, easing = GLIDE)) }

    Box(Modifier.fillMaxSize()
        // Dark only where the panel is: what is playing behind stays in view.
        .background(Brush.verticalGradient(0.25f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.72f)))
        .followRemote().onPreviewKeyEvent { presses++; false }) {
        val shape = RoundedCornerShape(16.dp)
        val tall = (if (stars.isEmpty()) 196 else 256) + if (why.isEmpty()) 0 else 44
        Box(Modifier.align(Alignment.BottomStart).padding(start = TV_SIDE, bottom = TV_TOP + 6.dp)
            .graphicsLayer { translationY = 40.dp.toPx() * rise.value; alpha = 1f - rise.value }
            .width(660.dp).height(tall.dp)
            .clip(shape).background(Tone.bg).border(1.dp, Tone.wash.copy(alpha = 0.1f), shape)) {
            // Larger than the card and cut by it, as on the home screen by the window.
            val frame = { s: LandShape -> sideFrame(s, 410f, 290f, right = 660f, top = (tall - 290f) / 2, over = 24f) }
            ModeLand(land?.art, mode, Modifier.fillMaxSize(), city) { s, _ -> frame(s) }
            Box(Modifier.fillMaxSize().veil(solid = 0.3f, half = 0.46f, clear = 0.72f, foot = 0.5f))
            land?.art?.shape?.let { s -> s.town(city)?.let { frame(s).at(it) } }?.let { p ->
                val tint = tintOf(mode)
                val bg = Tone.bg
                Canvas(Modifier.fillMaxSize()) {
                    val at = Offset(p.x.dp.toPx(), p.y.dp.toPx())
                    drawCircle(bg.copy(alpha = 0.6f), 7.dp.toPx(), at)
                    drawCircle(tint, 4.5.dp.toPx(), at)
                }
            }

            Column(Modifier.padding(start = 28.dp, top = 20.dp)) {
                Text(statusOf(conn), style = Type.strong.copy(fontSize = 16.sp, color = tintOf(mode),
                    fontFeatureSettings = "tnum"), maxLines = 1)
                BasicText(countryName(code), maxLines = 1, softWrap = false,
                    style = TvType.display(46), autoSize = FitText(46.sp, floor = 22.dp),
                    modifier = Modifier.widthIn(max = 380.dp).offset(x = (-2).dp))
                var now by remember { mutableStateOf(System.currentTimeMillis() / 1000) }
                LaunchedEffect(until) { while (now < until) { now = System.currentTimeMillis() / 1000; delay(1000) } }
                Text(if (until > 0) retrySaid(until, now) else why.ifEmpty { server?.let {
                        if (it.gone) "This server is not in the list any more" else it.whole }.orEmpty() },
                    style = if (why.isEmpty()) TvType.body else TvType.note, maxLines = if (why.isEmpty()) 1 else 3,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 420.dp))
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvButton(when (mode) {
                        Mode.BUSY -> "Cancel"
                        Mode.ON -> "Disconnect"
                        Mode.FAIL -> "Try again"
                        else -> "Connect"
                    }, {
                        if (SystemClock.uptimeMillis() - turned > 700) {
                            if (mode == Mode.BUSY || mode == Mode.ON) core.disconnect() else start(picked)
                        }
                    }, Modifier.widthIn(min = 118.dp).focusRequester(go), strong = true, height = 46.dp)
                    TvButton("Open SABI-VPN", onWindow, height = 46.dp)
                }
            }

            // The starred countries by name: a press goes there.
            if (stars.isNotEmpty()) Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(bottom = 14.dp)
                .horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                for (s in stars) TvWord(countryName(s.country), {
                    if (s.country != code || (mode != Mode.ON && mode != Mode.BUSY)) {
                        core.remember(s.pick)
                        start(s.pick)
                    }
                }, Modifier.semantics { contentDescription = "Connect to ${countryName(s.country)}" },
                    if (s.country == code) Tone.text else Tone.textMuted)
            }
        }
    }
}
