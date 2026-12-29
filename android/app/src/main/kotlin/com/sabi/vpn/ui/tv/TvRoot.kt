package com.sabi.vpn.ui.tv

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sabi.vpn.HomeRow
import com.sabi.vpn.data.Mode
import com.sabi.vpn.data.PinRun
import com.sabi.vpn.data.SabiVpnCore
import com.sabi.vpn.data.Setup
import com.sabi.vpn.data.Way
import com.sabi.vpn.ui.HomeState
import com.sabi.vpn.ui.LocalFeel
import com.sabi.vpn.ui.hintOf
import com.sabi.vpn.ui.isChosen
import com.sabi.vpn.ui.providerName
import com.sabi.vpn.ui.rememberConnector
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.turnedAwayUntil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class At { HOME, PICKER, SETTINGS, LINK, SURFSHARK }

/** The television's window: which screen is up, and what the core says for it. */
@Composable
fun TvRoot(core: SabiVpnCore, homeAsks: Int = 0) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val conn by core.conn.collectAsStateWithLifecycle()
    val realIp by core.realIp.collectAsStateWithLifecycle()
    val realIpAsked by core.realIpAsked.collectAsStateWithLifecycle()
    val seen by core.seen.collectAsStateWithLifecycle()
    val seenFailed by core.seenFailed.collectAsStateWithLifecycle()
    val traffic by core.traffic.collectAsStateWithLifecycle()
    val countries by core.countries.collectAsStateWithLifecycle()
    val serverCount by core.serverCount.collectAsStateWithLifecycle()
    val loaded by core.loaded.collectAsStateWithLifecycle()
    val picked by core.picked.collectAsStateWithLifecycle()
    val favourites by core.favourites.collectAsStateWithLifecycle()
    val sort by core.sort.collectAsStateWithLifecycle()
    val way by core.way.collectAsStateWithLifecycle()
    val tunnel by core.tunnel.collectAsStateWithLifecycle()
    val accounts by core.accounts.collectAsStateWithLifecycle()
    val onFile by core.hasCredentials.collectAsStateWithLifecycle()
    val reach by core.reach.collectAsStateWithLifecycle()
    val setup by core.setup.collectAsStateWithLifecycle()
    val pinRun by core.pinRun.collectAsStateWithLifecycle()
    val update by core.update.collectAsStateWithLifecycle()
    val feel by core.feel.collectAsStateWithLifecycle()
    val connector = rememberConnector(core)

    var at by rememberSaveable { mutableStateOf(At.HOME) }
    var spot by rememberSaveable { mutableStateOf(HomeSpot.GO) }
    var page by rememberSaveable { mutableStateOf(TvPage.ACCOUNTS) }
    LaunchedEffect(homeAsks) { if (homeAsks > 0) { at = At.HOME; spot = HomeSpot.GO } }

    // Arrows from the first press, on a box that thinks it was touched.
    val input = LocalInputModeManager.current
    LaunchedEffect(Unit) { input.requestInputMode(InputMode.Keyboard) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val watch = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_START) { com.sabi.vpn.ShareGuests.inFront = true; core.meter(true) }
            if (e == Lifecycle.Event.ON_STOP) { com.sabi.vpn.ShareGuests.inFront = false; core.meter(false) }
        }
        lifecycle.addObserver(watch)
        onDispose { lifecycle.removeObserver(watch); core.meter(false) }
    }
    LaunchedEffect(conn.mode, conn.since) { if (conn.mode != Mode.OFF) connector.said = null }
    LaunchedEffect(way, tunnel.ready) { if (way != Way.PROVIDER && !tunnel.ready) core.setWay(Way.PROVIDER) }
    // Opened with "Connect when SABI-VPN opens" on. A TV connects to what was chosen only.
    LaunchedEffect(loaded) {
        if (loaded && core.takeOpened() && isChosen(core.picked.value)) connector.connect(core.picked.value)
    }
    LaunchedEffect(Unit) { core.refreshList() }
    LaunchedEffect(Unit) { core.events.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } }

    val hasAccount = accounts.any { it.signedIn } || onFile
    val usable = hasAccount && serverCount > 0
    // Removing the account does not end its connection, and Disconnect is on Home.
    val up = conn.mode == Mode.ON || conn.mode == Mode.BUSY
    LaunchedEffect(loaded, hasAccount, serverCount) {
        if (loaded && hasAccount && serverCount == 0 && !setup.running && setup.step != "failed") core.prepareServers()
    }

    LaunchedEffect(favourites, usable, picked) {
        delay(600)
        if (usable) core.stars().let { withContext(Dispatchers.IO) { HomeRow.sync(context, it.map { s -> s.country }, isChosen(picked)) } }
    }

    // The chosen server itself, for its town and whose it is.
    val server by rememberServer(core, picked, conn, countries)
    val names = remember(countries) { countries.associate { it.code to it.name } }
    val (hint, bad) = connector.said ?: hintOf(conn, way, seen, seenFailed, loaded, serverCount, countries.size,
        hasAccount, picked, names, null)
    LaunchedEffect(hint, bad) { core.note(hint, bad) }

    CompositionLocalProvider(LocalFeel provides feel.copy(haptics = false)) {
        Box(Modifier.fillMaxSize().background(Tone.bg).followRemote()) {
            when {
                at == At.SURFSHARK -> TvSurfshark(core, onDone = { at = if (usable) At.SETTINGS else At.HOME },
                    onBack = { at = if (usable) At.SETTINGS else At.HOME })
                at == At.LINK -> TvLink(core, onSurfshark = { at = At.SURFSHARK }, onBack = { at = At.SETTINGS })
                at == At.SETTINGS -> TvSettings(core, page, onLink = { at = At.LINK }, onSurfshark = { at = At.SURFSHARK },
                    onPage = { page = it }, onClose = { at = At.HOME })
                !loaded -> Unit
                !hasAccount && !up -> TvLink(core, onSurfshark = { at = At.SURFSHARK }, onBack = null)
                !usable && !up -> TvSetup(setup, pinRun, onRetry = { scope.launch { core.prepareServers() } },
                    onDirect = { scope.launch { core.prepareServers(only = setup.provider.ifEmpty { null },
                        route = "direct", fetch = false) } },
                    onSettings = { at = At.SETTINGS })
                at == At.PICKER -> TvPicker(TvPickerModel(countries, favourites, sort, picked, reach,
                    exitsIn = { core.exitsIn(it) }, onSort = { core.setSort(it) },
                    onStar = { scope.launch { core.toggleFavourite(it) } },
                    onTest = { code -> core.testReach(code).let { if (it.ok) "" else it.text } },
                    onTestAll = { core.quickTest().let { if (it.ok) "" else it.text } },
                    onStop = { core.cancelReach() },
                    onChoose = { code ->
                        core.remember(code)
                        spot = HomeSpot.GO
                        at = At.HOME
                        connector.connect(code)
                    })) { at = At.HOME }
                else -> TvHome(HomeState(conn = conn, realIp = realIp, realIpAsked = realIpAsked, seen = seen,
                    seenFailed = seenFailed, traffic = traffic, way = way, tunnelReady = tunnel.ready, picked = picked,
                    pickLabel = "", countries = countries.size, serverCount = serverCount, loaded = loaded,
                    hasCredentials = hasAccount, deadCount = 0, hint = hint, hintBad = bad,
                    retryAt = if (connector.said == null && conn.mode == Mode.FAIL)
                        turnedAwayUntil(conn.failure.orEmpty()) else 0),
                    server, spot, { spot = it }, update,
                    onGo = { if (conn.mode == Mode.BUSY || conn.mode == Mode.ON) core.disconnect() else connector.connect(picked) },
                    onPick = { at = At.PICKER }, onSettings = { at = At.SETTINGS }, onUpdate = { core.installUpdate() })
            }
            TvGuest(core)
        }
    }
}

/** An account and no servers yet: getting them, or why that stopped. */
@Composable
private fun TvSetup(setup: Setup, run: PinRun, onRetry: () -> Unit, onDirect: () -> Unit, onSettings: () -> Unit) {
    val failed = setup.step == "failed"
    val first = remember { FocusRequester() }
    LaunchedEffect(failed) { try { first.requestFocus() } catch (e: Exception) { } }
    Column(Modifier.fillMaxSize().padding(start = TV_SIDE, end = TV_SIDE), verticalArrangement =
        androidx.compose.foundation.layout.Arrangement.Center, horizontalAlignment = Alignment.Start) {
        Text(if (failed) "The servers did not arrive" else "Getting your servers", style = TvType.big)
        Spacer(Modifier.height(12.dp))
        Text(when {
            failed && setup.noTunnel -> "Checking their addresses is set to go through a connection that is not up. Check them directly?"
            failed -> setup.error
            setup.step == "pinning" && run.total > 0 -> "Checking addresses, ${run.done} of ${run.total}. This happens once."
            else -> "Asking ${providerName(setup.provider).ifEmpty { "your provider" }} for its list…"
        }, style = TvType.body, modifier = Modifier.width(560.dp))
        Spacer(Modifier.height(22.dp))
        if (!failed) Box(Modifier.width(560.dp).height(4.dp).background(Tone.control)) {
            Box(Modifier.fillMaxWidth(if (run.total > 0) (run.done.toFloat() / run.total).coerceIn(0.02f, 1f) else 0.02f)
                .height(4.dp).background(Tone.ok))
        }
        TvButtons(Modifier.padding(top = 20.dp)) {
            if (failed) TvButton(if (setup.noTunnel) "Check directly" else "Try again",
                if (setup.noTunnel) onDirect else onRetry, Modifier.width(190.dp).focusRequester(first), strong = true)
            TvButton("Settings", onSettings, Modifier.width(140.dp).then(if (failed) Modifier else Modifier.focusRequester(first)))
        }
    }
}
