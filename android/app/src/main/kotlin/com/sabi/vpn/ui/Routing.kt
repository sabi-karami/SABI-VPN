package com.sabi.vpn.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sabi.vpn.data.InstalledApp
import com.sabi.vpn.data.SabiVpnCore
import com.sabi.vpn.data.Said
import com.sabi.vpn.data.SplitMode
import com.sabi.vpn.data.isRange
import com.sabi.vpn.ui.theme.Mono
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.theme.Type
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Settings → Routing, the desktop's screen on a phone. Its first card, how
 * Windows is sent through SABI-VPN, has no place here - Android always goes by
 * the tunnel. The rest is the same: what happens if it drops, and the split
 * tunnel. The split itself is the service's and the core's (SabiVpnService
 * .splitInto, mobile/core/split.go); this only reads and writes its prefs,
 * and like the desktop's Apply, a change is used from the next connect.
 */

private val SPLIT_SAID = mapOf(
    SplitMode.OFF to "Everything goes through SABI-VPN.",
    SplitMode.BYPASS to "Everything goes through SABI-VPN except what is listed here, which goes straight out.",
    SplitMode.ONLY to "Only what is listed here goes through SABI-VPN. Everything else goes straight out.",
)

/** Why Iranian sites turns Leak protection on, and what is open while it is off. */
internal fun leakSaid(guard: Boolean, mode: SplitMode): String {
    val how = if (mode == SplitMode.BYPASS)
        "an app can reach an Iranian address straight from this ${com.sabi.vpn.Device.word} over WebRTC and learn your real address"
    else "your browser can give away your real address over WebRTC"
    return if (guard) "Leak protection is on with Iranian sites. Without it, $how."
        else "Leak protection is off: $how. Turn it on in Settings."
}

@Composable
fun ColumnScope.RoutingScreen(core: SabiVpnCore, allowLan: Boolean, onApps: () -> Unit, onSites: () -> Unit,
                              onIran: () -> Unit) {
    val plan by core.split.collectAsStateWithLifecycle()
    val pending by core.splitPending.collectAsStateWithLifecycle()
    val guard by core.webrtcGuard.collectAsStateWithLifecycle()
    var lanSaid by remember { mutableStateOf("") }

    SetCap("If it drops")
    SetGroup { AlwaysOnRow() }
    Text("Turn on Always-on VPN there, and Block connections without VPN with it: Android then keeps " +
        "everything off the internet whenever SABI-VPN is not connected.",
        style = Type.rowNote, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))

    SetCap("This phone")
    SetGroup {
        SRow("Reach the local network", "printer, router, NAS and adb stay reachable", Glyph.wifi,
            end = {
                Toggle(allowLan, { on ->
                    val up = core.setAllowLan(on)
                    lanSaid = if (up) "Takes effect on the next connect." else ""
                })
            })
    }
    SaidLine(lanSaid, modifier = Modifier.padding(horizontal = 4.dp))

    SetCap("Split tunnel")
    SetGroup {
        Column(Modifier.padding(12.dp)) {
            Segment(SplitMode.entries, plan.mode, { it.label }, { core.setSplitMode(it) })
            Text(SPLIT_SAID.getValue(plan.mode), style = Type.rowNote,
                modifier = Modifier.padding(start = 2.dp, end = 2.dp, top = 10.dp))
        }
        Column(Modifier.alpha(if (plan.mode == SplitMode.OFF) 0.45f else 1f)) {
            RowLine()
            SRow("Iranian sites and apps", listOfNotNull(
                "banks, shops and apps that refuse a foreign address",
                plan.iranOwn.size.takeIf { it > 0 }?.let { "$it added" },
                plan.iranOff.size.takeIf { it > 0 }?.let { "$it taken out" }).joinToString(" · "),
                Glyph.mapPin, end = {
                    Toggle(plan.iran, { core.setSplitIran(it) })
                    Spacer(Modifier.width(8.dp))
                    Icon(Glyph.chevRight, null, Modifier.size(15.dp), tint = Tone.textOff)
                }, onClick = onIran)
            RowLine()
            SRow("Apps", when (plan.apps.size) {
                0 -> "none chosen"
                1 -> "1 chosen"
                else -> "${plan.apps.size} chosen"
            }, Glyph.phone, tag = plan.apps.size.takeIf { it > 0 }?.toString(), onClick = onApps)
            RowLine()
            SRow("Sites", when (plan.domains.size) {
                0 -> "no domains or addresses"
                1 -> "1 domain or address"
                else -> "${plan.domains.size} domains or addresses"
            }, Glyph.globe, tag = plan.domains.size.takeIf { it > 0 }?.toString(), onClick = onSites)
        }
    }
    when {
        plan.mode != SplitMode.OFF && plan.empty ->
            SaidLine("Nothing is listed, so everything still goes through SABI-VPN.", bad = true,
                modifier = Modifier.padding(horizontal = 4.dp))
        pending -> SaidLine("Changed while connected: used from the next connect.",
            modifier = Modifier.padding(horizontal = 4.dp))
    }
    // Off, the preset does nothing on a phone, and there is nothing to explain.
    if (plan.iran && plan.mode != SplitMode.OFF) {
        Text(leakSaid(guard, plan.mode), style = Type.rowNote,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
    }
}

/** An app's own icon, drawn small, read off the main thread. */
@Composable
private fun AppIcon(pkg: String) {
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(null, pkg) {
        value = withContext(Dispatchers.IO) {
            try {
                context.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap()
            } catch (e: Exception) {
                null
            }
        }
    }
    Box(Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)).background(Tone.card2)) {
        icon?.let { Image(it, null, Modifier.size(36.dp)) }
    }
}

/** Routing → Apps: every launchable app, with a switch each; the chosen ones first. */
@Composable
fun ColumnScope.SplitAppsScreen(core: SabiVpnCore) {
    val plan by core.split.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    val apps by produceState<List<InstalledApp>?>(null) { value = core.installedApps() }
    // Laid out once per search, so a row does not jump to the top under the
    // finger that just switched it on.
    val order = remember(apps, query) {
        val q = query.trim().lowercase()
        apps.orEmpty()
            .filter { q.isEmpty() || it.label.lowercase().contains(q) || it.pkg.contains(q) }
            .sortedWith(compareBy({ it.pkg !in plan.apps }, { it.label.lowercase() }))
    }
    Column(Modifier.padding(horizontal = 16.dp)) {
        Text(if (plan.mode == SplitMode.ONLY) "The apps switched on go through SABI-VPN; the rest go straight out."
            else "The apps switched on go straight out, not through SABI-VPN.",
            style = Type.rowNote, modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 10.dp))
        Field(query, { query = it }, "Search the apps")
        SetCap("Apps", end = if (apps == null) "" else "${plan.apps.size} of ${apps.orEmpty().size}")
    }
    LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp)) {
        if (apps == null) item { Text("Reading the apps…", style = Type.rowNote, modifier = Modifier.padding(8.dp)) }
        items(order, key = { it.pkg }) { a ->
            val on = a.pkg in plan.apps
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).press { core.setSplitApp(a.pkg, !on) }
                    .padding(horizontal = 6.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppIcon(a.pkg)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.label, style = Type.rowName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (a.iranian && plan.iran) "on the Iranian list already" else a.pkg,
                        style = Type.rowNote.copy(color = if (a.iranian && plan.iran) Tone.teal else Tone.textOff),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(10.dp))
                Toggle(on, { core.setSplitApp(a.pkg, it) })
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/** Routing → Sites: domains, addresses and ranges, added by typing them. */
@Composable
fun ColumnScope.SplitSitesScreen(core: SabiVpnCore) {
    val plan by core.split.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var said by remember { mutableStateOf<Said?>(null) }

    Text("A domain takes every name under it: example.com covers www.example.com too. Addresses " +
        "and ranges like 5.6.0.0/16 work as well, and several can be pasted at once.",
        style = Type.rowNote, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Field(text, { text = it }, "example.com", Modifier.weight(1f), mono = true)
        Spacer(Modifier.width(8.dp))
        Btn("Add", {
            scope.launch {
                val got = core.addSplitDomain(text)
                said = got
                if (got.ok) text = ""
            }
        }, enabled = text.isNotBlank(), strong = true)
    }
    said?.let { SaidLine(it.text, bad = !it.ok, modifier = Modifier.padding(horizontal = 4.dp)) }

    SetCap("Sites", end = "${plan.domains.size}")
    if (plan.domains.isEmpty()) {
        Text("Nothing added yet.", style = Type.rowNote, modifier = Modifier.padding(horizontal = 4.dp))
    } else {
        SetGroup {
            plan.domains.forEachIndexed { i, d ->
                if (i > 0) RowLine()
                Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(d, style = Type.rowName.copy(fontFamily = Mono, fontSize = 14.sp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    IconButton(Glyph.x, "Remove $d", { core.removeSplitDomain(d) }, size = 40.dp)
                }
            }
        }
    }
}

/**
 * Routing → Iranian sites: the preset's domains and address ranges, the
 * person's own added on top, and any line of it taken out. The desktop's
 * page of the same name.
 */
@Composable
fun ColumnScope.IranSitesScreen(core: SabiVpnCore) {
    val plan by core.split.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val lists by produceState<Pair<List<String>, List<String>>?>(null) { value = core.iranLists() }
    var ranges by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var said by remember { mutableStateOf<Said?>(null) }

    val (names, nets) = remember(plan.iranOwn) { plan.iranOwn.partition { !isRange(it) } }
    val preset = lists?.let { if (ranges) it.second else it.first }.orEmpty()
    val own = if (ranges) nets else names
    val off = remember(plan.iranOff) { plan.iranOff.toSet() }
    val shown = remember(preset, own, query) {
        val q = query.trim().lowercase()
        // The person's own first: they are few, and the list is long.
        (own.map { it to true } + preset.filter { it !in own }.map { it to false })
            .filter { q.isEmpty() || q in it.first }
    }

    Column(Modifier.padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Field(text, { text = it; said = null }, "example.com or 5.160.0.0/16", Modifier.weight(1f), mono = true)
            Spacer(Modifier.width(8.dp))
            Btn("Add", {
                scope.launch {
                    val got = core.addIran(text)
                    said = got.said
                    text = got.left
                    got.lines.firstOrNull()?.let { ranges = isRange(it); query = "" }
                }
            }, enabled = text.isNotBlank(), strong = true)
        }
        said?.let { SaidLine(it.text, bad = !it.ok, modifier = Modifier.padding(horizontal = 4.dp)) }
        if (!plan.iran || plan.mode == SplitMode.OFF) {
            SaidLine(if (!plan.iran) "Iranian sites is switched off in Routing, so this list is not in use."
                else "The split tunnel is off in Routing, so this list is not in use.",
                modifier = Modifier.padding(horizontal = 4.dp))
        }
        Spacer(Modifier.height(12.dp))
        Segment(listOf(false, true), ranges, { r ->
            val n = lists?.let { (if (r) it.second.size + nets.size else it.first.size + names.size) }
            (if (r) "Ranges" else "Domains") + if (n == null) "" else " · $n"
        }, { ranges = it })
        Spacer(Modifier.height(8.dp))
        Field(query, { query = it }, "Search the list")
        Spacer(Modifier.height(8.dp))
    }
    LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp)) {
        if (lists != null && shown.isEmpty()) {
            item { Text("Nothing matches.", style = Type.rowNote, modifier = Modifier.padding(8.dp)) }
        }
        items(shown, key = { it.first }) { (line, mine) ->
            val out = !mine && line in off
            Row(Modifier.fillMaxWidth().padding(start = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(line, style = Type.rowName.copy(fontFamily = Mono, fontSize = 14.sp,
                        color = if (out) Tone.textOff else Tone.text),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (mine || out) {
                        Text(if (mine) "added by you" else "taken out", style = Type.rowNote)
                    }
                }
                Spacer(Modifier.width(8.dp))
                if (out) Btn("Put back", { core.flipIran(line) })
                else IconButton(Glyph.x, if (mine) "Remove $line" else "Take $line out",
                    { said = null; if (mine) core.removeIran(line) else core.flipIran(line) }, size = 40.dp)
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}
