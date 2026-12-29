package com.sabi.vpn.ui.tv

import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.sabi.vpn.Accounts
import com.sabi.vpn.Device
import com.sabi.vpn.data.SabiVpnCore
import com.sabi.vpn.data.SS_BAD_2FA
import com.sabi.vpn.data.Said
import com.sabi.vpn.data.SurfsharkLogin
import com.sabi.vpn.link.LinkAddress
import com.sabi.vpn.link.LinkDirect
import com.sabi.vpn.link.LinkPayload
import com.sabi.vpn.link.LinkServer
import com.sabi.vpn.link.LinkWifi
import com.sabi.vpn.ui.SabiVpnMark
import com.sabi.vpn.ui.brandMark
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.theme.Type
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.floor

/** What the link screen has to show: a code, or why there is none. */
class TvLinkState {
    /** The address in the code, or "" while there is none. */
    var code by mutableStateOf("")
        internal set
    var said by mutableStateOf<Said?>(null)
        internal set
    /** The five minutes ran out. */
    var expired by mutableStateOf(false)
        internal set
    var left by mutableIntStateOf(0)
        internal set
    /** The television's own Wi-Fi is wanted, and [wifi] is what it is called once it is up. */
    var direct by mutableStateOf(false)
        internal set
    var wifi by mutableStateOf<LinkWifi?>(null)
        internal set
    internal var turn by mutableIntStateOf(0)

    fun again(direct: Boolean = this.direct) {
        this.direct = direct
        expired = false
        said = null
        turn++
    }
}

private const val LINK_SECONDS = 5 * 60

private const val PROTON = "Proton VPN needs a separate sign-in for the TV, once, on the phone."

/** Waits for a phone for as long as this is on the screen, and no longer. */
@Composable
fun rememberTvLink(core: SabiVpnCore): TvLinkState {
    val ctx = LocalContext.current
    val s = remember { TvLinkState() }
    LaunchedEffect(s.turn) {
        val key = LinkPayload.newKey()
        val server = LinkServer(Device.name(ctx), key) { packed ->
            val said = core.linkTake(packed)
            s.said = said
            said.ok to said.text
        }
        val own = if (s.direct) LinkDirect(ctx) else null
        try {
            val open = own?.open()
            val host = if (own != null) open?.host else LinkAddress.mine()
            when {
                own != null && open == null -> { s.said = Said.no("This TV cannot make a Wi-Fi of its own. Turn on " +
                    "your phone's hotspot, connect the TV to it, and show the code again."); return@LaunchedEffect }
                host == null -> { s.said = Said.no("This TV is on no network, so a phone cannot reach it that way.")
                    return@LaunchedEffect }
                !server.start() -> { s.said = Said.no("The TV could not listen for a phone. Restart SABI-VPN."); return@LaunchedEffect }
            }
            s.wifi = open?.wifi
            s.code = LinkAddress(host!!, server.port, key, wifi = open?.wifi).web()
            for (n in LINK_SECONDS downTo 1) {
                s.left = n
                delay(1000)
                if (s.said?.ok == true) return@LaunchedEffect
            }
            // Off the screen and shut, both: a code somebody photographed is no use.
            s.expired = true
        } finally {
            s.code = ""
            s.wifi = null
            server.close()
            // The answer is still on its way out over that network.
            if (own != null) closeSoon(own)
        }
    }
    return s
}

private fun closeSoon(own: LinkDirect) {
    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ own.close() }, 2500)
}

/**
 * Linking a phone. The first thing a new television shows, and later under
 * Accounts; [onBack] is null for the first of those, where there is nowhere
 * to go back to.
 */
@Composable
fun TvLink(core: SabiVpnCore, onSurfshark: () -> Unit, onBack: (() -> Unit)?) {
    if (onBack != null) BackHandler(onBack = onBack)
    val s = rememberTvLink(core)
    val ctx = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) s.again(direct = true)
        else s.said = Said.no("Without that permission the TV cannot make a Wi-Fi of its own. Turn on your phone's " +
            "hotspot and connect the TV to it instead.")
    }
    fun direct() {
        if (ContextCompat.checkSelfPermission(ctx, LinkDirect.permission) == PackageManager.PERMISSION_GRANTED)
            s.again(direct = true)
        else try { ask.launch(LinkDirect.permission) } catch (e: Exception) { s.again(direct = true) }
    }
    // On no network there is no shared one either: the TV's own, without being asked for it. Once.
    LaunchedEffect(Unit) { if (LinkAddress.mine() == null) direct() }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { first.requestFocus() } catch (e: Exception) { } }

    val done = s.said?.ok == true
    // Shown for a moment, then the window goes on to what arrived.
    LaunchedEffect(done) { if (done && onBack != null) { delay(3500); onBack() } }
    Box(Modifier.fillMaxSize().background(Tone.bg)) {
        Row(Modifier.padding(start = TV_SIDE, top = TV_TOP), verticalAlignment = Alignment.CenterVertically) {
            SabiVpnMark(Modifier.size(30.dp))
            Spacer(Modifier.width(11.dp))
            Text("SABI-VPN", style = Type.strong.copy(fontSize = 20.sp))
        }
        Column(Modifier.padding(start = TV_SIDE, top = 118.dp).width(440.dp).fillMaxHeight()) {
            Text(if (done) "Linked" else "Bring your accounts from your phone",
                style = TvType.display(43))
            Spacer(Modifier.height(16.dp))
            Text(when {
                done -> "This TV now has ${s.said?.text}."
                s.said != null -> s.said!!.text
                s.expired -> "That code was only good for five minutes. Show a new one when the phone is in your hand."
                s.direct && s.code.isEmpty() -> "Starting a Wi-Fi of its own…"
                s.direct -> "In SABI-VPN on the phone, open Settings, then Link a TV, and scan this. The phone joins the " +
                    "TV for a moment. No shared Wi-Fi and no internet are needed. $PROTON"
                else -> "In SABI-VPN on the phone, open Settings, then Link a TV, and scan this. It asks what to send. Both " +
                    "have to be on the same Wi-Fi. No SABI-VPN on the phone yet? Its camera opens a page that gets it. $PROTON"
            }, style = TvType.body.copy(color = if (s.said?.ok == false) Tone.fail else Tone.textMuted))
            s.wifi?.let {
                Spacer(Modifier.height(12.dp))
                // For a phone before Android 10, which cannot be told to join it.
                Text("Or join it by hand", style = TvType.note)
                Text("${it.name}  ${it.pass}", style = TvType.mono.copy(color = Tone.text))
            }
            if (!done) {
                Spacer(Modifier.height(26.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    // One button that is always here, whatever it offers just now, so the remote never loses its place.
                    val stuck = s.code.isEmpty() && (s.expired || s.said != null)
                    TvButton(when {
                        stuck -> "Show a new code"
                        s.direct -> "Use the shared Wi-Fi"
                        else -> "Not on the same Wi-Fi"
                    }, { when { stuck -> s.again(); s.direct -> s.again(direct = false); else -> direct() } },
                        Modifier.width(242.dp).focusRequester(first))
                    if (stuck && !s.direct) TvButton("No shared Wi-Fi", ::direct, Modifier.width(172.dp))
                    else TvButton("Surfshark code", onSurfshark, Modifier.width(176.dp))
                }
            }
        }
        Column(Modifier.align(Alignment.CenterEnd).padding(end = TV_SIDE), horizontalAlignment = Alignment.End) {
            if (s.code.isNotEmpty()) {
                QrCode(s.code, 352.dp)
                Text("%d:%02d left".format(java.util.Locale.US, s.left / 60, s.left % 60), style = TvType.mono,
                    modifier = Modifier.padding(top = 12.dp))
            }
        }
    }
}

/** What the Surfshark screen has to show, turn by turn. */
private enum class Code { ASKING, SHOWN, OTP, FINISHING, STOPPED }

/** Codes shown one after another before it stops and waits to be asked. */
private const val CODES = 3

/**
 * Surfshark's own login code, for a television with no phone that has SABI-VPN:
 * its page is opened by any phone, signed in to there, and says yes to the
 * code. No password is typed here or seen.
 */
@Composable
fun TvSurfshark(core: SabiVpnCore, onDone: () -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var at by remember { mutableStateOf(Code.ASKING) }
    // Not out of the middle of keeping an account.
    BackHandler { if (at != Code.FINISHING) onBack() }
    var login by remember { mutableStateOf<SurfsharkLogin?>(null) }
    var said by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var otp by remember { mutableStateOf("") }
    var turn by remember { mutableIntStateOf(0) }
    val first = remember { FocusRequester() }
    val field = remember { FocusRequester() }

    suspend fun trade(code: String) {
        at = Code.FINISHING
        said = ""
        val r = core.finishSurfshark(token, code)
        if (r.ok) { core.markIntroSeen(); onDone(); return }
        said = r.text
        otp = ""
        at = if (r.code == SS_BAD_2FA) Code.OTP else Code.STOPPED
    }

    // Keyed on the turn and on nothing it sets itself, or it would cancel the
    // trade halfway.
    LaunchedEffect(turn) {
        at = Code.ASKING
        said = ""
        for (n in 1..CODES) {
            val (r, got) = core.beginSurfshark()
            if (!r.ok || got == null) {
                said = "Surfshark did not answer on this line. Bring the account from SABI-VPN on your phone instead."
                at = Code.STOPPED
                return@LaunchedEffect
            }
            login = got
            at = Code.SHOWN
            while (android.os.SystemClock.elapsedRealtime() < got.expiresAt) {
                delay(3000)
                val now = core.checkSurfshark(got)
                if (now.refused.isNotEmpty()) { said = now.refused; at = Code.STOPPED; return@LaunchedEffect }
                if (now.waiting || now.token.isEmpty()) continue
                token = now.token
                if (now.otp) at = Code.OTP else trade("")
                return@LaunchedEffect
            }
        }
        said = "Nobody said yes to the code. Show a new one when the phone is in your hand."
        at = Code.STOPPED
    }
    LaunchedEffect(at == Code.OTP) { try { (if (at == Code.OTP) field else first).requestFocus() } catch (e: Exception) { } }

    Box(Modifier.fillMaxSize().background(Tone.bg)) {
        Column(Modifier.padding(start = TV_SIDE, top = 92.dp).width(450.dp).fillMaxHeight()) {
            Icon(brandMark(Accounts.SURFSHARK), null, Modifier.size(34.dp), tint = Tone.surfshark)
            Spacer(Modifier.height(16.dp))
            Text(if (at == Code.OTP) "One more code" else "Sign in to Surfshark", style = TvType.big)
            Spacer(Modifier.height(12.dp))
            Text(when (at) {
                Code.ASKING -> "Asking Surfshark for a code…"
                Code.SHOWN -> "Scan this with any phone. Sign in to Surfshark on the page it opens, check that it shows " +
                    "the code below, and approve it. The TV goes on by itself."
                Code.OTP -> "Surfshark wants the one from your authenticator app."
                Code.FINISHING -> "Finishing the sign-in…"
                Code.STOPPED -> said
            }, style = TvType.body.copy(color = if (at == Code.STOPPED) Tone.fail else Tone.textMuted))
            if (at == Code.SHOWN) Text(login?.code.orEmpty(), modifier = Modifier.padding(top = 18.dp),
                style = TvType.mono.copy(fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = 3.sp, color = Tone.text))
            if (at == Code.OTP) {
                Spacer(Modifier.height(16.dp))
                TvField(otp, { otp = it.filter(Char::isDigit).take(8) }, "Two-factor code", Modifier.focusRequester(field),
                    mono = true, digits = true) { if (otp.isNotEmpty()) scope.launch { trade(otp) } }
                TvSaid(said, bad = true)
            }
            TvButtons(Modifier.padding(top = 18.dp)) {
                // Always the same first button, so the remote never loses its place.
                TvButton(when (at) { Code.OTP -> "Continue"; Code.STOPPED -> "Show a new code"; else -> "Back" }, {
                    when (at) {
                        Code.OTP -> if (otp.isNotEmpty()) scope.launch { trade(otp) }
                        Code.STOPPED -> turn++
                        else -> onBack()
                    }
                }, Modifier.width(206.dp).focusRequester(first), strong = at == Code.OTP || at == Code.STOPPED,
                    enabled = at != Code.FINISHING && (at != Code.OTP || otp.isNotEmpty()))
            }
        }
        if (at == Code.SHOWN) login?.let {
            Box(Modifier.align(Alignment.CenterEnd).padding(end = TV_SIDE)) { QrCode(it.url, 330.dp) }
        }
    }
}

/** A QR code, dark on white with its quiet edge: what every camera reads. */
@Composable
fun QrCode(text: String, side: Dp, modifier: Modifier = Modifier) {
    val m = remember(text) {
        Encoder.encode(text, ErrorCorrectionLevel.L, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8")).matrix
    }
    Box(modifier.background(Color.White, RoundedCornerShape(side / 18)).padding(side / 14)) {
        Canvas(Modifier.size(side - side / 7)) {
            // Whole pixels, so no hairline shows between two dark squares.
            val cell = floor(size.minDimension / m.width)
            val edge = floor((size.minDimension - cell * m.width) / 2)
            for (y in 0 until m.height) for (x in 0 until m.width) if (m.get(x, y).toInt() == 1)
                drawRect(Color(0xFF0B0D14), Offset(edge + x * cell, edge + y * cell), Size(cell, cell))
        }
    }
}
