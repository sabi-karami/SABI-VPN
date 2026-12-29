package com.sabi.vpn.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sabi.vpn.data.Conn
import com.sabi.vpn.data.Exit
import com.sabi.vpn.data.Mode
import com.sabi.vpn.data.SabiVpnCore
import com.sabi.vpn.ui.FitText
import com.sabi.vpn.ui.HomeState
import com.sabi.vpn.ui.Lands
import com.sabi.vpn.ui.SabiVpnMark
import com.sabi.vpn.ui.countryName
import com.sabi.vpn.ui.countryOfPick
import com.sabi.vpn.ui.isChosen
import com.sabi.vpn.ui.providerName
import com.sabi.vpn.ui.rate
import com.sabi.vpn.ui.retrySaid
import com.sabi.vpn.ui.serverNumber
import com.sabi.vpn.ui.stageOf
import com.sabi.vpn.ui.theme.Mono
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.theme.Type
import com.sabi.vpn.ui.updateSaid
import kotlinx.coroutines.delay

/** What on the home screen the remote was on, so that coming back lands there. */
enum class HomeSpot { GO, PICK, SETTINGS, UPDATE }

/**
 * What was chosen, as a server to show: that server; or, with a country or a
 * city, the one it is connected to now, and before that any of them.
 */
@Composable
internal fun rememberServer(core: SabiVpnCore, picked: String, conn: Conn, vararg again: Any?): State<TvServer?> {
    val at = if (conn.mode == Mode.ON) conn.exitAddress else ""
    return produceState<TvServer?>(null, picked, at, *again) {
        val e = if (isChosen(picked)) core.chosen(picked, at.isNotEmpty()) else null
        value = when {
            !isChosen(picked) -> null
            e != null || picked.startsWith("file:") -> TvServer.of(e)
            else -> core.placeOf(picked)?.let { TvServer(it, "", "", null, any = true) } ?: TvServer.of(null)
        }
    }
}

/** The chosen server as the television says it. [gone]: it is not in the list any more. */
class TvServer(val city: String, val number: String, val by: String, val ms: Int?, val gone: Boolean = false,
               /** A country or a city was chosen, and which of its servers it will be is not known yet. */
               val any: Boolean = false) {
    /** "Frankfurt #812, through NordVPN". */
    val whole get() = if (any) "Whichever server ${if (city.isEmpty()) "there" else "in $city"} answers first" else listOf(listOf(city, number).filter { it.isNotEmpty() }.joinToString(" "), through)
        .filter { it.isNotEmpty() }.joinToString(", ")
    val through get() = if (by.isEmpty()) "" else "through $by"

    companion object {
        fun of(e: Exit?) = if (e == null) TvServer("", "", "", null, gone = true)
            else TvServer(e.cityName, serverNumber(e.host).orEmpty(), providerName(e.provider), e.ms.takeIf { _ -> e.ok == true })
    }
}

/**
 * The television's home: the chosen country as the land it is, to the right
 * and as large as the screen takes, with the server's town marked on it. Dark
 * while there is no connection; the sun comes up over that town once there is
 * one. Everything there is to read and press stands at the lower left.
 *
 * With no server chosen it is the viewer's own country, which is where sites
 * see them until then.
 */
@Composable
fun TvHome(
    s: HomeState, server: TvServer?, spot: HomeSpot, onSpot: (HomeSpot) -> Unit,
    update: SabiVpnCore.UpdateState?,
    onGo: () -> Unit, onPick: () -> Unit, onSettings: () -> Unit, onUpdate: () -> Unit,
) {
    val mode = s.conn.mode
    // Only what somebody chose is connected to: there is no picking for them here.
    val chosen = isChosen(s.picked)
    val code = countryOfPick(s.picked).lowercase().takeIf { chosen && it.length == 2 } ?: ""
    // Not in the list any more: there is nothing to connect to until another is chosen.
    val gone = chosen && server?.gone == true && mode != Mode.BUSY && mode != Mode.ON
    val focus = remember { HomeSpot.entries.associateWith { FocusRequester() } }
    LaunchedEffect(Unit) {
        val at = if ((spot == HomeSpot.UPDATE && update == null) || (spot == HomeSpot.PICK && !chosen)) HomeSpot.GO else spot
        try { focus.getValue(at).requestFocus() } catch (e: Exception) { }
    }
    fun Modifier.spot(at: HomeSpot) = focusRequester(focus.getValue(at)).onFocusChanged { if (it.isFocused) onSpot(at) }

    val mine = code.ifEmpty { s.realIp?.country?.ifEmpty { null } ?: remember { clockCountry() } }
    val land by rememberLand(mine)
    val art = land?.art
    val city = server?.city.orEmpty().takeIf { chosen }.orEmpty()

    Box(Modifier.fillMaxSize().background(Tone.bg)) {
        ModeLand(art, mode, Modifier.fillMaxSize(), city, ::homeFrame)
        Box(Modifier.fillMaxSize().veil())
        // Not before its land is there to stand on.
        if (chosen && server != null && !server.gone && !(server.any && server.city.isEmpty()) && land?.of == mine) {
            val shape = art?.shape
            val town = remember(shape, city) { shape?.town(city) }
            // Some of Firefox's say no more than the country, which is written large already.
            val label = city.takeUnless { town == null && (it == countryName(code) || it == "USA") }.orEmpty()
            Pin(if (shape == null || town == null) null else homeFrame(shape, town).at(town), label, when (mode) {
                    Mode.ON -> s.seen?.ip ?: if (s.seenFailed) "could not check" else "checking"
                    Mode.FAIL -> pinSaid(s.conn.failure.orEmpty())
                    else -> server.ms?.let { "$it ms" }.orEmpty()
                }, tintOf(mode), up = mode == Mode.ON)
        }

        Row(Modifier.padding(start = TV_SIDE, top = TV_TOP), verticalAlignment = Alignment.CenterVertically) {
            SabiVpnMark(Modifier.size(24.dp))
            Spacer(Modifier.width(9.dp))
            Text("SABI-VPN", style = Type.strong.copy(fontSize = 16.sp))
            if (update != null) TvWord(updateSaid(update), { if (update.phase.isEmpty()) onUpdate() },
                Modifier.padding(start = 14.dp).spot(HomeSpot.UPDATE), Tone.mint)
        }

        Column(Modifier.align(Alignment.BottomStart).padding(start = TV_SIDE, bottom = 36.dp)) {
            Text(statusOf(s.conn), style = Type.strong.copy(fontSize = 17.sp, lineHeight = 24.sp, color = tintOf(mode),
                fontFeatureSettings = "tnum"), maxLines = 1)
            BasicText(if (chosen) countryName(code) else "Choose a server", maxLines = 1, softWrap = false,
                style = TvType.display(72), autoSize = FitText(72.sp, floor = 30.dp),
                // Its first letter's own margin, which shows at this size.
                modifier = Modifier.widthIn(max = 490.dp).offset(x = (-3).dp))
            Spacer(Modifier.height(6.dp))
            Text(subOf(s, code, server, chosen), style = TvType.body.copy(lineHeight = 23.sp), maxLines = 5,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 440.dp))
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvButton(when {
                    mode == Mode.BUSY -> "Cancel"
                    mode == Mode.ON -> "Disconnect"
                    !chosen || gone -> "See the servers"
                    mode == Mode.FAIL -> "Try again"
                    else -> "Connect"
                }, if (gone || (!chosen && mode != Mode.BUSY && mode != Mode.ON)) onPick else onGo,
                    Modifier.widthIn(min = 118.dp).spot(HomeSpot.GO), strong = true, height = 48.dp)
                if (chosen && !gone) TvButton("Change server", onPick, Modifier.spot(HomeSpot.PICK), height = 48.dp)
                TvWord("Settings", onSettings, Modifier.align(Alignment.CenterVertically).spot(HomeSpot.SETTINGS), size = 17.sp)
            }
            Spacer(Modifier.height(16.dp))
            Foot(s)
        }
    }
}

/**
 * The country this television's clock is set to: whose land to show until it
 * is known, or on a line where nothing answers. Only a picture goes by it.
 */
private fun clockCountry(): String = try {
    android.icu.util.TimeZone.getRegion(java.util.TimeZone.getDefault().id).takeIf { it.length == 2 }.orEmpty()
} catch (e: Exception) {
    ""
}

/** Under the country's name: why it failed, or where and through whom. */
private fun subOf(s: HomeState, code: String, server: TvServer?, chosen: Boolean): String = when {
    s.conn.mode == Mode.FAIL && s.hint.isNotEmpty() -> s.hint
    // Said over what the connection says: a permission not given, no server there.
    s.hintBad && s.hint.isNotEmpty() -> s.hint
    !chosen -> "Test them and take the one you want."
    server == null -> ""
    server.gone -> "This server is not in the list any more"
    s.conn.mode == Mode.ON && s.seen != null -> {
        // Some are sold as one country and come out in another.
        val there = Lands.name(s.seen.country) == Lands.name(code) && server.city.isNotEmpty()
        listOf("Sites see you in " + if (there) server.city else countryName(s.seen.country), server.through)
            .filter { it.isNotEmpty() }.joinToString(", ")
    }
    else -> server.whole
}

internal fun statusOf(conn: Conn) = when (conn.mode) {
    Mode.ON -> "Connected"
    Mode.BUSY -> stageOf(conn.note)
    Mode.FAIL -> "Could not connect"
    else -> "Not connected"
}

/** At the town, when it failed: which way, in two words, or nothing where that takes a sentence. */
internal fun pinSaid(why: String) = when {
    why.startsWith("credentials-refused") || why.startsWith("turned-away") -> "refused"
    Regex("^all-refused: \\d+ (timed out|filtered|hung up|not listening)$").matches(why) -> "no answer"
    else -> ""
}

internal fun tintOf(mode: Mode) = when (mode) {
    Mode.ON -> Tone.ok
    Mode.BUSY -> Tone.work
    Mode.FAIL -> Tone.fail
    else -> Tone.textMuted
}

/** Under the buttons: how long it has been up and what is moving; or who sites see, and when to try again. */
@Composable
private fun Foot(s: HomeState) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    val on = s.conn.mode == Mode.ON
    LaunchedEffect(s.retryAt, on) {
        while (on || now < s.retryAt) {
            now = System.currentTimeMillis() / 1000
            delay(1000)
        }
    }
    val style = TvType.note.copy(fontSize = 15.sp, lineHeight = 20.sp, color = Tone.textOff, fontFeatureSettings = "tnum")
    Box(Modifier.heightIn(min = 20.dp)) {
        if (on) {
            val up = (now - s.conn.since).coerceAtLeast(0)
            val clock = "%d:%02d:%02d".format(java.util.Locale.US, up / 3600, up / 60 % 60, up % 60)
            Text(clock + if (s.traffic.live) "   ↓ ${rate(s.traffic.downRate)}   ↑ ${rate(s.traffic.upRate)}" else "",
                style = TvType.mono.copy(fontSize = 15.sp), maxLines = 1)
        } else if (s.retryAt > 0) Text(retrySaid(s.retryAt, now), style = style.copy(color = Tone.text), maxLines = 1)
        else Text(buildAnnotatedString {
            val at = s.realIp
            if (at == null) append(if (s.realIpAsked) "Could not check where sites see you" else "Checking where sites see you")
            else {
                append(if (at.country.isEmpty()) "Sites see you as " else "Sites see you in ${countryName(at.country)}, ")
                withStyle(SpanStyle(fontFamily = Mono, fontWeight = FontWeight.Normal, color = Tone.textMuted)) { append(at.ip) }
            }
        }, style = style, maxLines = 1)
    }
}
