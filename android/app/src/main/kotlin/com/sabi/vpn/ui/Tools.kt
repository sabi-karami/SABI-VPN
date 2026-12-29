package com.sabi.vpn.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sabi.vpn.PhoneExport
import com.sabi.vpn.data.Mode
import com.sabi.vpn.data.NO_SS
import com.sabi.vpn.data.Way
import com.sabi.vpn.data.MultiLive
import com.sabi.vpn.data.PoolServer
import com.sabi.vpn.data.SabiVpnCore
import com.sabi.vpn.data.Said
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.theme.Type
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// Three screens the desktop has and the phone did not: the connection shared
// on the Wi-Fi or hotspot, servers exported as a file for another phone, and
// several servers at once on ports of their own. Each is a Settings screen.

// -- the server list the export and multi connection screens pick from -----------

/** How many rows are drawn before the search has to narrow it: a scroll, not a census. */
private const val SHOWN = 60

private fun PoolServer.place(): String {
    val city = exit.cityName.ifEmpty { exit.nick }.ifEmpty { exit.city }
    return if (city.isEmpty()) countryName else "$countryName · $city"
}

private fun PoolServer.matches(q: String): Boolean {
    if (q.isEmpty()) return true
    val n = q.lowercase()
    return countryName.lowercase().contains(n) || country.lowercase() == n ||
        exit.cityName.lowercase().contains(n) || exit.nick.lowercase().contains(n) ||
        exit.host.lowercase().contains(n) || exit.ip.startsWith(n)
}

@Composable
private fun ProviderMark(provider: String) {
    when (provider) {
        "windscribe", "surfshark", "nordvpn", "firefox", "proton" ->
            Icon(brandMark(provider), providerName(provider), Modifier.size(18.dp), tint = brandColor(provider))
        else -> Text(provider.take(1).uppercase(), style = Type.mono.copy(fontSize = 10.sp, color = Tone.textMuted))
    }
}

/**
 * Search, a provider filter when there are two, and the rows. [chosen] is
 * ticked; [onPick] is a tap. [full] greys out the rows not already chosen.
 */
@Composable
private fun ServerPicker(
    pool: List<PoolServer>?, chosen: Set<String>, full: Boolean, onPick: (PoolServer) -> Unit,
) {
    var q by remember { mutableStateOf("") }
    var who by remember { mutableStateOf("all") }
    val providers = remember(pool) { pool.orEmpty().map { it.exit.provider }.distinct().sorted() }

    Field(q, { q = it }, "Country, city, name or address")
    if (providers.size > 1) {
        Spacer(Modifier.height(8.dp))
        Segment(listOf("all") + providers, who, {
            when (it) { "all" -> "Both"; "surfshark" -> "Surfshark"; "windscribe" -> "Windscribe"; else -> it }
        }, { who = it })
    }
    Spacer(Modifier.height(10.dp))

    if (pool == null) {
        Text("Reading the servers…", style = Type.small, modifier = Modifier.padding(8.dp))
        return
    }
    if (pool.isEmpty()) {
        Text("No pinned servers yet. Pin them in Settings → Servers; a server not pinned to an " +
            "address cannot be handed to another app.", style = Type.small, modifier = Modifier.padding(8.dp))
        return
    }
    val hits = pool.filter { (who == "all" || it.exit.provider == who) && it.matches(q.trim()) }
    if (hits.isEmpty()) {
        Text("Nothing matches.", style = Type.small, modifier = Modifier.padding(8.dp))
        return
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .border(1.dp, Tone.divider, RoundedCornerShape(14.dp)),
    ) {
        hits.take(SHOWN).forEachIndexed { i, s ->
            if (i > 0) Divider()
            val on = s.exit.file in chosen
            val enabled = on || !full
            Row(
                Modifier.fillMaxWidth()
                    .tap(enabled) { onPick(s) }
                    .background(if (on) Tone.ok.copy(alpha = 0.07f) else Tone.bg.copy(alpha = 0f))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Flag(s.country, 22.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.place(), style = Type.strong.copy(fontSize = 14.sp,
                        color = if (enabled) Tone.text else Tone.textOff),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.exit.ip, style = Type.mono.copy(fontSize = 11.sp, color = Tone.textOff), maxLines = 1)
                }
                s.exit.ms?.let { ms ->
                    Text("$ms ms", style = Type.mono.copy(fontSize = 11.sp, color = Tone.textMuted),
                        modifier = Modifier.padding(end = 8.dp))
                }
                ProviderMark(s.exit.provider)
                Spacer(Modifier.width(10.dp))
                Box(
                    Modifier.size(20.dp).clip(CircleShape)
                        .background(if (on) Tone.ok else Tone.bg.copy(alpha = 0f))
                        .border(1.5.dp, if (on) Tone.ok else Tone.textOff, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (on) Icon(Glyph.check, null, Modifier.size(12.dp), tint = Tone.ink)
                }
            }
        }
    }
    if (hits.size > SHOWN) {
        Text("${hits.size - SHOWN} more - type to narrow it.", style = Type.small,
            modifier = Modifier.padding(top = 8.dp, start = 4.dp))
    }
}

// -- export for phones -------------------------------------------------------------

@Composable
fun ExportScreen(core: SabiVpnCore) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pool by remember { mutableStateOf<List<PoolServer>?>(null) }
    val picks = remember { mutableStateListOf<String>() }
    var name by remember { mutableStateOf("relay-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())) }
    var said by remember { mutableStateOf<Said?>(null) }
    var pending by remember { mutableStateOf("") }
    // Said after the file is saved: a relay that set the ports but could not
    // keep them past a restart.
    var note by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    val plan by core.tunnel.collectAsStateWithLifecycle()
    val way by core.way.collectAsStateWithLifecycle()
    // Through the relay by default when the relay is what this phone is
    // using now, as on the desktop; straight otherwise.
    var through by remember { mutableStateOf(way != Way.PROVIDER) }
    val relayed = through && plan.hasSs && plan.domain.isNotEmpty()

    LaunchedEffect(Unit) { pool = core.everyServer() }
    val byFile = remember(pool) { pool.orEmpty().associateBy { it.exit.file } }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val text = pending
        pending = ""
        if (uri == null || text.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val r = core.writeExport(uri, text)
            said = if (r.ok) Said(true, "Saved. Import it in sing-box, Hiddify or NekoBox as a profile." +
                (if (note.isNotEmpty()) " $note" else "")) else r
        }
    }

    /** The file's text, or null with the reason said. */
    suspend fun made(): Pair<String, String>? {
        val clean = try { PhoneExport.cleanName(name) } catch (e: PhoneExport.Invalid) {
            said = Said(false, e.message.orEmpty()); return null
        }
        if (relayed) said = Said(true, "Setting up a port on your relay for each server…")
        working = true
        val (text, why) = try { core.exportText(picks.toList(), relayed) } finally { working = false }
        if (text == null) { said = Said(false, why); return null }
        note = why
        said = null
        return clean to text
    }

    Pane(icon = Glyph.archive, title = "In the file",
        pill = "${picks.size} of ${PhoneExport.MAX_SERVERS}", pillGood = picks.isNotEmpty(),
        help = "One sing-box profile with every server you pick. sing-box, Hiddify, NekoBox and " +
            "other sing-box apps import it whole, and use whichever server answers fastest. " +
            "Twelve at most: the profile asks each server whether it answers, on a timer, and " +
            "a provider counts each of those as a sign-in - too many, and it locks the account.") {
        if (picks.isEmpty()) {
            Text("Nothing yet. Tick servers below.", style = Type.small)
        } else {
            for (f in picks.toList()) {
                val s = byFile[f]
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (s != null) Flag(s.country, 18.dp) else Spacer(Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(s?.place() ?: f, style = Type.body.copy(color = Tone.text), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (s != null) ProviderMark(s.exit.provider)
                    IconButton(Glyph.x, "Take it out", { picks.remove(f) }, size = 36.dp, quiet = true)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Field(name, { name = it; said = null }, "File name")
        Text("$name.json".takeIf { name.isNotBlank() && !name.trim().endsWith(".json") } ?: name.trim(),
            style = Type.mono.copy(fontSize = 11.sp, color = Tone.textOff), modifier = Modifier.padding(top = 6.dp, start = 4.dp))
        // Only with a relay key saved. Through it, the phone that imports the
        // file dials the relay and the relay dials each exit, so the line
        // between that phone and the exit is the relay's. Over Shadowsocks
        // only: sing-box apps have no client for the relay's WebSocket.
        if (plan.domain.isNotEmpty()) {
            Text("ROUTE", style = Type.eyebrow, modifier = Modifier.padding(start = 4.dp, top = 14.dp, bottom = 8.dp))
            Segment(listOf(false, true), relayed, { if (it) "Through relay" else "Straight" },
                { through = it; said = null }, enabled = plan.hasSs)
            RoutePath(if (relayed) plan.domain else null)
            if (!plan.hasSs) {
                Text(NO_SS, style = Type.small, modifier = Modifier.padding(top = 6.dp, start = 4.dp))
            }
        }
        ButtonRow {
            Btn("Save as…", {
                scope.launch {
                    val (clean, text) = made() ?: return@launch
                    pending = text
                    saver.launch("$clean.json")
                }
            }, strong = true, enabled = picks.isNotEmpty() && !working, icon = Glyph.arrowDown)
            Btn("Share", {
                scope.launch {
                    val (clean, text) = made() ?: return@launch
                    if (note.isNotEmpty()) said = Said(true, note)
                    val file = core.exportForSharing(clean, text)
                    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("application/json")
                        .putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    ctx.startActivity(Intent.createChooser(send, "Send $clean.json"))
                }
            }, enabled = picks.isNotEmpty() && !working)
        }
        said?.let { SaidLine(it.text, bad = !it.ok) }
        Text(if (relayed) "Each server becomes a port on your relay that leaves by it, and the file holds " +
            "their password - not your account's sign-in, which stays on the relay. Whoever has the " +
            "file can use your relay and the accounts behind it."
        else "The file carries your account's sign-in in plain text - that is what the other app " +
            "needs to use it. Whoever has the file can use the account.",
            style = Type.small.copy(color = Tone.work), modifier = Modifier.padding(top = 10.dp))
    }

    Spacer(Modifier.height(14.dp))
    Text("SERVERS", style = Type.eyebrow, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
    ServerPicker(pool, picks.toSet(), picks.size >= PhoneExport.MAX_SERVERS) { s ->
        said = null
        if (s.exit.file in picks) picks.remove(s.exit.file)
        else if (picks.size < PhoneExport.MAX_SERVERS) picks.add(s.exit.file)
    }
}

// -- multi connection -----------------------------------------------------------

@Composable
fun MultiScreen(core: SabiVpnCore) {
    val scope = rememberCoroutineScope()
    val slots by core.multi.collectAsStateWithLifecycle()
    val live by core.multiLive.collectAsStateWithLifecycle()
    var pool by remember { mutableStateOf<List<PoolServer>?>(null) }
    var said by remember { mutableStateOf<Said?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { pool = core.everyServer() }
    LaunchedEffect(Unit) {
        while (isActive) {
            core.refreshMulti()
            delay(1500)
        }
    }
    val byFile = remember(pool) { pool.orEmpty().associateBy { it.exit.file } }
    val open = live.values.count { it.state == "on" }
    val plan by core.tunnel.collectAsStateWithLifecycle()
    val way by core.way.collectAsStateWithLifecycle()

    Pane(icon = Glyph.layers, title = "Ports",
        pill = if (slots.isEmpty()) "none" else "$open of ${slots.size} open", pillGood = open > 0,
        help = "Each row is one server on one port of this phone. Nothing is routed into them: " +
            "an app you point at 127.0.0.1 and that port goes out by that server, and " +
            "everything else stays where it was - connected through SABI-VPN or not. HTTP and " +
            "SOCKS5 on the same port. Only apps on this phone can reach them.") {
        if (slots.isEmpty()) {
            Text("Add a server below. It gets a port of its own, from 9101 up.", style = Type.small)
        }
        slots.forEachIndexed { i, slot ->
            if (i > 0) Divider()
            SlotRow(slot.port, byFile[slot.file], live[slot.port] ?: MultiLive(), busy,
                relay = slot.relay, relayHost = plan.domain.takeIf { plan.ready },
                onRelay = { on -> said = core.multiSetRelay(slot.port, on)?.let { Said(false, it) } },
                onPort = { p -> scope.launch { said = core.multiSetPort(slot.port, p)?.let { Said(false, it) } } },
                onStart = { scope.launch { busy = true; core.multiStart(slot.port); busy = false } },
                onStop = { scope.launch { core.multiStop(slot.port) } },
                onRemove = { scope.launch { core.multiRemove(slot.port) } })
        }
        if (slots.isNotEmpty()) ButtonRow {
            Btn("Open all", {
                scope.launch {
                    busy = true
                    // One at a time: each signs in on its own, and a burst
                    // of sign-ins is what a provider is suspicious of.
                    for (s in slots) if (live[s.port]?.state != "on") core.multiStart(s.port)
                    busy = false
                }
            }, strong = true, enabled = !busy && open < slots.size)
            Btn("Close all", { scope.launch { core.multiStopAll() } }, enabled = open > 0, danger = true)
        }
        said?.let { SaidLine(it.text, bad = !it.ok) }
    }

    Spacer(Modifier.height(14.dp))
    Text("ADD A SERVER", style = Type.eyebrow, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
    ServerPicker(pool, slots.map { it.file }.toSet(), slots.size >= PhoneExport.MAX_SERVERS) { s ->
        val existing = slots.firstOrNull { it.file == s.exit.file }
        said = if (existing != null) {
            Said(false, "Already on port ${existing.port}.")
        } else {
            // Through the relay when the relay is what this phone is using.
            core.multiAdd(s.exit.file, relay = way != Way.PROVIDER)?.let { Said(false, it) }
        }
    }
}

@Composable
private fun SlotRow(
    port: Int, server: PoolServer?, live: MultiLive, busy: Boolean,
    relay: Boolean, relayHost: String?, onRelay: (Boolean) -> Unit,
    onPort: (Int) -> Unit, onStart: () -> Unit, onStop: () -> Unit, onRemove: () -> Unit,
) {
    var typed by remember(port) { mutableStateOf(port.toString()) }
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (server != null) Flag(server.country, 20.dp) else Spacer(Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(server?.place() ?: "Not in the list any more", style = Type.strong.copy(fontSize = 14.sp),
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (server != null) ProviderMark(server.exit.provider)
            Spacer(Modifier.width(8.dp))
            when (live.state) {
                "on" -> Pill(if (live.clients > 0) "${live.clients} using" else "open", dot = true)
                "failed" -> Pill("failed", color = Tone.fail)
                else -> Pill("closed", good = false)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("127.0.0.1:", style = Type.mono.copy(color = Tone.textOff))
            Field(typed, { typed = it.filter(Char::isDigit).take(5) }, "port",
                modifier = Modifier.width(92.dp), mono = true, keyboard = KeyboardType.Number)
            if (typed != port.toString()) {
                IconButton(Glyph.check, "Use this port", { typed.toIntOrNull()?.let(onPort) }, size = 40.dp, tint = Tone.ok)
            }
            // Shown once a relay key is saved, or while a row still says
            // relay after the key was removed - so it can be switched back.
            if (relayHost != null || relay) {
                ViaChip(relay, enabled = live.state != "on" && !busy && (relay || relayHost != null),
                    onToggle = { onRelay(!relay) })
            }
            Spacer(Modifier.weight(1f))
            if (live.state == "on") {
                IconButton(Glyph.minus, "Close this port", onStop, size = 40.dp)
            } else {
                IconButton(Glyph.bolt, "Open this port", onStart, size = 40.dp, tint = Tone.ok,
                    enabled = !busy && server != null)
            }
            IconButton(Glyph.x, "Remove", onRemove, size = 40.dp, tint = Tone.fail)
        }
        if (relay && relayHost != null) {
            Text("through $relayHost", style = Type.mono.copy(fontSize = 11.sp, color = Tone.textOff),
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
        if (live.state == "failed" && live.error.isNotEmpty()) SaidLine(live.error, bad = true)
    }
}

/**
 * The desktop's "relay" toggle on a Multi row: teal and filled when the row
 * goes through the relay, a hairline outline when it goes straight. Locked
 * while the port is open, because an open port holds its way to the exit.
 */
@Composable
private fun ViaChip(on: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    val shape = RoundedCornerShape(50)
    val c = if (on) Tone.teal else Tone.textOff
    Box(
        Modifier
            .height(26.dp)
            .clip(shape)
            .background(if (on) Tone.teal.copy(alpha = 0.10f) else Tone.bg.copy(alpha = 0f))
            .border(1.dp, if (on) Tone.teal.copy(alpha = 0.55f) else Tone.textOff.copy(alpha = 0.35f), shape)
            .press(enabled, shape, onClick = onToggle)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text("relay", style = Type.small.copy(color = c.copy(alpha = if (enabled || on) 1f else 0.5f),
            fontSize = 11.5.sp, fontWeight = FontWeight.W600), maxLines = 1, softWrap = false)
    }
}

/** phone ── relay ── exit, or phone ── exit: what the file's route will be. */
@Composable
private fun RoutePath(relayHost: String?) {
    @Composable
    fun wire() = Box(Modifier.padding(horizontal = 6.dp).width(16.dp).height(1.dp).background(Tone.textOff.copy(alpha = 0.5f)))
    val hop = Type.mono.copy(fontSize = 11.sp, color = Tone.textOff)
    Row(Modifier.padding(top = 8.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("phone", style = hop)
        wire()
        if (relayHost != null) {
            Text(relayHost, style = hop.copy(color = Tone.teal, fontWeight = FontWeight.W600),
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            wire()
        }
        Text("exit", style = hop)
    }
}

// -- share this connection ---------------------------------------------------------

@Composable
fun ShareScreen(core: SabiVpnCore) {
    val scope = rememberCoroutineScope()
    val conn by core.conn.collectAsStateWithLifecycle()
    val on by core.lanShare.collectAsStateWithLifecycle()
    val port by core.lanSharePort.collectAsStateWithLifecycle()
    val lan by core.lanState.collectAsStateWithLifecycle()
    val asking by com.sabi.vpn.ShareGuests.asking.collectAsStateWithLifecycle()
    val up = conn.mode == Mode.ON
    var said by remember { mutableStateOf<Said?>(null) }

    LaunchedEffect(Unit) {
        while (isActive) {
            core.refreshLanShare()
            delay(2500)
        }
    }

    var portText by remember(port) { mutableStateOf(port.toString()) }
    suspend fun keep(): Said =
        if (portText != port.toString()) core.setLanSharePort(portText.toIntOrNull() ?: 0) else Said.OK

    Pane(icon = Glyph.wifi, title = "Wi-Fi and hotspot",
        pill = when {
            !on -> "off"
            !up -> "waits for connect"
            lan.on -> "sharing"
            else -> "starting"
        }, pillGood = on && lan.on,
        help = "Phones and laptops on the same Wi-Fi, or on this phone's hotspot, use SABI-VPN's " +
            "connection through this phone. SABI-VPN asks you about each new device, and until " +
            "you allow it, it gets nothing.") {
        ToggleRow("Let other devices use it", null, on) { v ->
            said = null
            scope.launch {
                val kept = if (v) keep() else Said.OK
                said = (if (kept.ok) core.setLanShare(v) else kept).takeIf { !it.ok }
            }
        }
        said?.let { SaidLine(it.text, bad = !it.ok) }
        if (on && said == null) {
            Text(when {
                !up -> "Other devices get through once SABI-VPN is connected."
                lan.using == 1 -> "1 device is using it."
                lan.using > 1 -> "${lan.using} devices are using it."
                else -> "Ready. Set up the other device as shown below."
            }, style = Type.small, modifier = Modifier.padding(top = 8.dp))
        }
    }

    val address = lan.addrs.firstOrNull().orEmpty()
    Pane(icon = Glyph.key, title = "Address and port") {
        Text("ADDRESS", style = Type.eyebrow, modifier = Modifier.padding(start = 4.dp))
        if (address.isEmpty()) {
            Text("No Wi-Fi or hotspot address. Join a Wi-Fi network, or turn on the hotspot.",
                style = Type.small, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
        } else {
            CopyLine(address, big = true) { core.copy(address) }
            if (lan.addrs.size > 1) {
                // Wi-Fi and a hotspot at once: which one depends on what the
                // other device joined, and the address tells them apart.
                Text("or " + lan.addrs.drop(1).joinToString(", ") + ", for a device on this phone's other network",
                    style = Type.small, modifier = Modifier.padding(start = 4.dp))
            }
        }
        Text("PORT", style = Type.eyebrow, modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 6.dp))
        Field(portText, { portText = it.filter(Char::isDigit).take(5); said = null }, "8877",
            mono = true, keyboard = KeyboardType.Number)
        if (portText != port.toString()) ButtonRow {
            Btn("Save", {
                scope.launch { said = keep().let { if (it.ok) Said(true, "Saved.") else it } }
            }, strong = true)
        }
    }

    Pane(icon = Glyph.phone, title = "Devices") {
        if (asking.isEmpty() && lan.guests.isEmpty()) {
            Text("None yet. The first time a device connects, SABI-VPN asks you about it.", style = Type.small)
        }
        // Waiting first, then who is in, then who was turned away.
        for ((i, g) in asking.withIndex()) {
            if (i > 0) Divider()
            GuestLine(g, "wants in") {
                Btn("Don't allow", { core.answerGuest(g.id, false) })
                Btn("Allow", { core.answerGuest(g.id, true) }, strong = true)
            }
        }
        for ((i, g) in lan.guests.withIndex()) {
            if (i > 0 || asking.isNotEmpty()) Divider()
            GuestLine(g, if (!g.ok) "turned away" else if (g.now) "using it" else "allowed") {
                if (g.ok) Btn("Remove", { core.forgetGuest(g.id) })
                else Btn("Allow", { core.answerGuest(g.id, true) })
            }
        }
    }

    var how by remember { mutableStateOf(ShareHow.IPHONE) }
    Pane(icon = Glyph.info, title = "What to enter on the other device") {
        Segment(ShareHow.entries, how, { it.label }, { how = it })
        Text(buildAnnotatedString {
            for ((i, step) in how.path.withIndex()) {
                if (i > 0) withStyle(SpanStyle(color = Tone.textOff)) { append("  ›  ") }
                // A step breaks before its arrow and never inside itself.
                withStyle(SpanStyle(color = Tone.text, fontWeight = FontWeight.W600)) {
                    append(step.replace(' ', '\u00a0'))
                }
            }
        }, style = Type.small.copy(fontSize = 13.sp, lineHeight = 21.sp),
            modifier = Modifier.padding(top = 14.dp, bottom = 10.dp))
        for (row in how.rows) {
            Divider()
            val value = when (row.holds) {
                ShareRow.Holds.ADDRESS -> address
                ShareRow.Holds.PORT -> portText
                ShareRow.Holds.SAID -> row.text
            }
            if (row.holds == ShareRow.Holds.SAID) {
                Row(Modifier.fillMaxWidth().padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(row.label, style = Type.small.copy(fontSize = 13.sp), modifier = Modifier.weight(1f))
                    Text(value, style = Type.strong.copy(fontSize = 13.sp))
                }
            } else {
                CopyLine(value.ifEmpty { "—" }, label = row.label) {
                    if (value.isNotEmpty()) core.copy(value)
                }
            }
        }
        Divider()
        Text(how.then, style = Type.small, modifier = Modifier.padding(top = 10.dp))
        Text("On this phone's hotspot the address changes when the hotspot is turned off and on again.",
            style = Type.small, modifier = Modifier.padding(top = 8.dp))
    }
}

/** One device: what it says it is, its address, and what can be done about it. */
@Composable
private fun GuestLine(g: com.sabi.vpn.ShareGuest, how: String, buttons: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(g.called, style = Type.strong.copy(fontSize = 14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${g.ip} · $how", style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        buttons()
    }
}

/**
 * A device wants in, asked wherever the app happens to be. The kind is what
 * the device says of itself, so the address is what stands out.
 */
@Composable
fun GuestDialog(core: SabiVpnCore) {
    val asking by com.sabi.vpn.ShareGuests.asking.collectAsStateWithLifecycle()
    // Put away, not answered: it stays on the sharing screen.
    var later by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(asking) { later = later intersect asking.map { it.id }.toSet() }
    val g = asking.firstOrNull { it.id !in later } ?: return
    val shape = RoundedCornerShape(18.dp)
    androidx.compose.ui.window.Dialog(onDismissRequest = { later = later + g.id }) {
        Column(Modifier.fillMaxWidth().clip(shape).background(Tone.bg).border(1.dp, Tone.border, shape).padding(20.dp)) {
            Text("Let this device in?", style = Type.strong.copy(fontSize = 17.sp))
            Text(g.ip, style = Type.mono.copy(fontSize = 24.sp, color = Tone.text), modifier = Modifier.padding(top = 12.dp))
            if (g.kind.isNotEmpty()) Text(g.called, style = Type.small, modifier = Modifier.padding(top = 2.dp))
            Text("It is on your network and wants to use this connection. Allow it only if it is yours or you " +
                "know whose it is.", style = Type.small, modifier = Modifier.padding(top = 12.dp, bottom = 16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                Btn("Don't allow", { core.answerGuest(g.id, false) })
                Btn("Allow", { core.answerGuest(g.id, true) }, strong = true)
            }
        }
    }
}

/** A value to be typed somewhere else; a tap copies it. */
@Composable
private fun CopyLine(value: String, label: String? = null, big: Boolean = false, onCopy: () -> Unit) {
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(900); copied = false } }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).tap { onCopy(); copied = true }
            .padding(vertical = if (big) 8.dp else 11.dp, horizontal = if (big) 4.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (label != null) Text(label, style = Type.small.copy(fontSize = 13.sp))
        Text(value, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = Type.mono.copy(fontSize = if (big) 22.sp else 13.5.sp, color = Tone.text),
            textAlign = if (label != null) androidx.compose.ui.text.style.TextAlign.End else null,
            modifier = Modifier.weight(1f).padding(start = if (label != null) 12.dp else 0.dp, end = 12.dp))
        Icon(if (copied) Glyph.check else Glyph.copy, if (label != null) "Copy ${label.lowercase()}" else "Copy",
            Modifier.size(16.dp), tint = if (copied) Tone.teal else Tone.textMuted)
    }
}

// -- always-on VPN ---------------------------------------------------------------

/**
 * Android's own always-on switch, one tap away. SABI-VPN cannot turn it on for
 * itself - only the person can, in Settings - but with it on Android starts
 * the tunnel at boot, and "Block connections without VPN" keeps everything
 * off the line while it is coming up.
 */
@Composable
fun AlwaysOnRow() {
    // With always-on, Android starts SABI-VPN when the phone starts and brings it
    // back if it stops. With "Block connections without VPN" as well, nothing
    // reaches the internet while SABI-VPN is not connected - a kill switch kept
    // by Android itself. The setting is Android's, so this row opens it.
    val ctx = LocalContext.current
    var said by remember { mutableStateOf("") }
    SRow("Always-on VPN", said.ifEmpty { "Android's VPN settings: the gear beside SABI-VPN" }, Glyph.shield) {
        said = try {
            ctx.startActivity(Intent(android.provider.Settings.ACTION_VPN_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ""
        } catch (e: Exception) {
            "No VPN settings screen here: look under Settings → Network"
        }
    }
}
