package com.sabi.vpn.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sabi.vpn.data.Account
import com.sabi.vpn.data.SabiVpnCore
import com.sabi.vpn.data.Said
import com.sabi.vpn.link.LinkAddress
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.theme.Type
import kotlinx.coroutines.launch

/**
 * A television's code was scanned: which accounts go to it. Nothing leaves
 * before Send is pressed, and the name and address it would go to are here to
 * be looked at first - a code is easy to print and stick over another.
 */
@Composable
fun LinkTvSheet(
    to: LinkAddress?, core: SabiVpnCore, accounts: List<Account>,
    onAdd: () -> Unit,
    /** Proton's sign-in for the TV: it answers in [SabiVpnCore.tvProton]. */
    onProton: () -> Unit,
    /** A sign-in is open over this: Back is its own. */
    covered: Boolean,
    onClose: () -> Unit,
) {
    // Kept while the sheet sinks away, when [to] is already gone.
    var last by remember { mutableStateOf(to) }
    if (to != null) last = to
    val scope = rememberCoroutineScope()
    var off by remember { mutableStateOf(emptySet<String>()) }
    var withProton by remember { mutableStateOf(true) }
    var sites by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var said by remember { mutableStateOf<Said?>(null) }
    LaunchedEffect(to) {
        if (to != null) { off = emptySet(); withProton = true; sites = true; busy = false; said = null }
        core.linking(to != null)
    }
    DisposableEffect(Unit) { onDispose { core.linking(false) } }
    // Proton replaces a sign-in's tokens each time they are used, so a copy on
    // the television and this phone's would put each other out: the TV gets one
    // of its own, made here.
    val proton by core.tvProton.collectAsStateWithLifecycle()
    LaunchedEffect(proton) { if (proton != null) withProton = true }
    val usable = accounts.filter { it.signedIn && it.provider != com.sabi.vpn.Accounts.PROTON }
    val chosen = usable.map { it.id }.toSet() - off
    val tv = last?.name?.ifEmpty { null } ?: "your TV"
    val done = said?.ok == true

    Sheet(to != null, "Link a TV", tv, { if (!busy) onClose() }) {
        if (done) {
            Spacer(Modifier.height(20.dp))
            Icon(Glyph.check, null, Modifier.size(34.dp), tint = Tone.mint)
            Spacer(Modifier.height(14.dp))
            Text("Sent to $tv", style = Type.title.copy(fontSize = 24.sp))
            Spacer(Modifier.height(8.dp))
            Text("It has ${said?.text}, and can connect by itself from now on. A password you change later " +
                "has to be sent again.", style = Type.body)
            Spacer(Modifier.height(24.dp))
            Btn("Done", onClose, Modifier.fillMaxWidth().height(52.dp), strong = true)
            return@Sheet
        }
        // Send stood here grey, with nothing to say what it was waiting for.
        val none = usable.isEmpty() && proton == null
        Text(if (none) "SABI-VPN on this phone is not signed in to anything yet, so there is nothing to send. Sign in " +
            "to an account first. The TV's code lasts five minutes: if it runs out meanwhile, scan the new one."
            else "SABI-VPN on the TV will sign in with what you send, the way this phone does. It goes " +
            "straight to the TV, encrypted for the code on its screen.", style = Type.body)
        SetCap("Accounts")
        SetGroup {
            usable.forEachIndexed { i, a ->
                if (i > 0) RowLine()
                SRow(a.providerName, a.label.takeIf { it != a.providerName }, brandMark(a.provider),
                    iconTint = brandColor(a.provider),
                    end = { Toggle(a.id in chosen, { on -> off = if (on) off - a.id else off + a.id }, !busy) })
            }
            if (usable.isNotEmpty()) RowLine()
            val given = proton
            if (given != null) SRow("Proton VPN", given.name, brandMark("proton"), iconTint = brandColor("proton"),
                end = { Toggle(withProton, { withProton = it }, !busy) })
            else SRow("Proton VPN", "needs a separate sign-in for the TV", brandMark("proton"), iconTint = brandColor("proton")) {
                if (!busy) onProton()
            }
            if (!none) {
                RowLine()
                SRow("Sign in to another", null, Glyph.plus) { if (!busy) onAdd() }
            }
        }
        if (proton == null) SaidLine("Proton VPN keeps a sign-in on one device only, so the TV needs its own, even if this " +
            "phone is signed in. You do it once, here on the phone. The other accounts are sent as they are.")
        SetCap("With them")
        SetGroup {
            SRow("Sites that go around SABI-VPN", "your split tunnel and Iranian sites, not its apps", Glyph.route,
                end = { Toggle(sites, { sites = it }, !busy) })
        }
        Spacer(Modifier.height(20.dp))
        val anything = chosen.isNotEmpty() || (withProton && proton != null)
        if (none) Btn("Sign in to an account", onAdd, Modifier.fillMaxWidth().height(52.dp), strong = true, enabled = !covered)
        else Btn(if (busy) "Sending…" else if (!anything) "Turn on an account to send" else "Send to $tv", {
            val at = to
            if (at != null) {
                busy = true
                said = null
                scope.launch {
                    said = core.linkSend(at, chosen, sites, withProton)
                    busy = false
                }
            }
        }, Modifier.fillMaxWidth().height(52.dp), strong = true, enabled = anything && !busy && !covered)
        said?.let { SaidLine(it.text, bad = !it.ok) }
        Box(Modifier.fillMaxWidth().padding(top = 14.dp), contentAlignment = Alignment.CenterStart) {
            Text(last?.wifi?.let { "Goes to the TV's own Wi-Fi, ${it.name}. Android asks you to join it, and this " +
                "phone leaves it when the sending is done." }
                ?: "Goes to ${last?.host}, on your network. Not your TV? Close this.", style = Type.rowNote)
        }
    }
}
