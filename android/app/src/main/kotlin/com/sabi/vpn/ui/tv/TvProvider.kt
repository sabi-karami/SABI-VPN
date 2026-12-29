package com.sabi.vpn.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sabi.vpn.Accounts
import com.sabi.vpn.data.LISTED_PINNED
import com.sabi.vpn.data.PROTON_PER_MAX
import com.sabi.vpn.data.ProviderCard
import com.sabi.vpn.data.SabiVpnCore
import com.sabi.vpn.data.Said
import com.sabi.vpn.ui.brandColor
import com.sabi.vpn.ui.brandMark
import com.sabi.vpn.ui.providerName
import com.sabi.vpn.ui.theme.Tone
import kotlinx.coroutines.launch

/** How many of a NordVPN city's servers the remote steps through; 0 is all of them. */
private val PER_CITY = listOf(5, 10, 20, 50, 0)

/** The same for a Proton city's. */
internal val PROTON_PER_CITY = listOf(1, 3, 5, 10, 20, PROTON_PER_MAX)

/** The step before or after [now] in [steps], for a number that may be none of them. */
internal fun perCityStep(now: Int, by: Int, steps: List<Int> = PER_CITY): Int {
    val at = steps.indexOf(now).takeIf { it >= 0 } ?: steps.indexOfFirst { it == 0 || it >= now }
    return steps[(at + by).coerceIn(0, steps.lastIndex)]
}

/** One provider: whether it is used, its accounts here, and its servers. */
@Composable
fun TvProvider(core: SabiVpnCore, provider: String, onGone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val all by core.accounts.collectAsStateWithLifecycle()
    val cards by core.cards.collectAsStateWithLifecycle()
    val on by core.providersOn.collectAsStateWithLifecycle()
    val failover by core.failover.collectAsStateWithLifecycle()
    val run by core.pinRun.collectAsStateWithLifecycle()
    val setup by core.setup.collectAsStateWithLifecycle()
    val accounts = all.filter { it.provider == provider }
    val card = cards[provider] ?: ProviderCard()
    val brand = brandColor(provider)
    var open by remember { mutableStateOf("") }
    var said by remember { mutableStateOf<Said?>(null) }
    var busy by remember { mutableStateOf("") }
    val first = remember { FocusRequester() }
    fun top() { try { first.requestFocus() } catch (e: Exception) { } }
    LaunchedEffect(Unit) { top() }
    LaunchedEffect(accounts.isEmpty()) { if (accounts.isEmpty()) onGone() }
    fun act(what: String, work: suspend () -> Said) {
        if (busy.isNotEmpty() || setup.running) return
        busy = what
        said = null
        scope.launch { said = work(); busy = "" }
    }

    Row(Modifier.fillMaxSize().background(Tone.bg)) {
        Column(Modifier.width(330.dp).padding(start = TV_SIDE, top = TV_TOP + 12.dp)) {
            Icon(brandMark(provider), null, Modifier.size(54.dp), tint = brand)
            Spacer(Modifier.height(16.dp))
            Text(providerName(provider), style = TvType.big)
            Spacer(Modifier.height(8.dp))
            Text(when {
                card.servers == 1 -> "1 server here"
                card.servers > 0 -> "${card.servers} servers here"
                else -> "No servers yet"
            }, style = TvType.body)
            accounts.firstOrNull { it.active }?.let { a ->
                if (a.usage.isNotEmpty()) Text(a.usage, style = TvType.note)
                if (a.limit.isNotEmpty()) Text(a.limit, style = TvType.note.copy(color = Tone.fail))
            }
            if (provider == Accounts.FIREFOX) Text("Web pages and most apps, 50 GB a month. Games and calls go nowhere: " +
                "Mozilla carries only web ports.", style = TvType.note, modifier = Modifier.padding(top = 10.dp))
        }
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())
            .padding(start = 40.dp, end = TV_SIDE, top = TV_TOP + 6.dp, bottom = TV_TOP)) {
            TvSwitch("Use its servers", "off leaves them out of the list, and keeps the account", on[provider] ?: true,
                Modifier.focusRequester(first)) { want -> scope.launch { said = core.setProviderOn(provider, want) } }
            accounts.forEach { a ->
                TvRow(a.label.ifEmpty { a.username }, note = if (a.signedIn) "" else "signed out: link the phone again",
                    end = { Text(if (a.active && a.signedIn) "in use" else "", style = TvType.note.copy(color = Tone.mint)) }) {
                    open = if (open == a.id) "" else a.id
                    said = null
                }
                if (open == a.id) TvButtons(Modifier.padding(start = 14.dp)) {
                    if (!a.active) TvButton("Use this one", { scope.launch {
                        said = core.useAccount(a.id); open = ""; top()
                    } }, Modifier.width(150.dp), height = 44.dp)
                    TvButton("Remove from this TV", { scope.launch {
                        // Off the button first: it goes with the account.
                        top()
                        val gone = core.removeAccount(a.id)
                        said = if (gone.ok) Said(true, "Removed here. The phone still has its own.") else gone
                        open = ""
                    } }, Modifier.width(210.dp), height = 44.dp)
                }
            }
            if (accounts.size > 1) TvSwitch("Try the next account", "when this one is turned away",
                failover[provider] ?: true) { core.setFailover(provider, it) }
            TvRow(if (card.servers == 0) "Get its servers" else "Update its servers", note = when {
                busy == "servers" && run.running && run.total > 0 -> "checking addresses, ${run.done} of ${run.total}"
                busy == "servers" -> "asking for the list…"
                else -> "the newest list; the ones you have stay until it arrives"
            }) { act("servers") {
                if (provider in LISTED_PINNED) core.pinnedServers(provider) else core.quickServers(provider) } }
            if (busy == "servers") androidx.compose.foundation.layout.Box(Modifier.padding(horizontal = 14.dp).fillMaxWidth()
                .height(3.dp).background(Tone.control)) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(
                    if (run.running && run.total > 0) (run.done.toFloat() / run.total).coerceIn(0.02f, 1f) else 0.02f)
                    .height(3.dp).background(brand))
            }
            when (provider) {
                Accounts.SURFSHARK -> {
                    val plan by core.pinPlan.collectAsStateWithLifecycle()
                    TvStep("Addresses per server", "more to fall back on; the next update adds them",
                        "${plan.maxIps}", enabled = !run.running) { by ->
                        scope.launch { core.setPinRoute(maxIps = (plan.maxIps + by).coerceIn(1, 10)) } }
                }
                Accounts.NORDVPN -> {
                    val per by core.nordPerCity.collectAsStateWithLifecycle()
                    TvStep("Servers per city", "the least loaded ones; the next update applies it",
                        if (per == 0) "all" else "$per") { by -> core.setNordPerCity(perCityStep(per, by)) }
                }
                Accounts.PROTON -> {
                    val per by core.protonPerCity.collectAsStateWithLifecycle()
                    TvStep("Servers per city", "more to fall back on, but a longer test; the next update applies it",
                        "$per") { by -> core.setProtonPerCity(perCityStep(per, by, PROTON_PER_CITY)) }
                }
                Accounts.WINDSCRIBE -> TvRow("Refresh the proxy password", note = if (busy == "refresh") "asking Windscribe…"
                    else "when its servers start turning the login away") { act("refresh") { core.windscribeRefresh() } }
            }
            said?.let { TvSaid(it.text, bad = !it.ok) }
        }
    }
}
