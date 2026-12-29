package com.sabi.vpn.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sabi.vpn.data.exitPort
import com.sabi.vpn.data.City
import com.sabi.vpn.data.Country
import com.sabi.vpn.data.Exit
import com.sabi.vpn.data.ReachRun
import com.sabi.vpn.data.Sort
import com.sabi.vpn.data.Source
import com.sabi.vpn.ui.theme.Mono
import com.sabi.vpn.ui.theme.Tone
import com.sabi.vpn.ui.theme.Type
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** What the picker needs from the core, as plain values and callbacks. */
class PickerModel(
    val countries: List<Country>,
    val favourites: Set<String>,
    val sort: Sort,
    val picked: String,
    val reach: ReachRun,
    val sources: List<Source>,
    val source: String,
    val exitsIn: suspend (String) -> List<Exit>,
    val onSort: (Sort) -> Unit,
    val onStar: (String) -> Unit,
    val onTest: (String) -> Unit,
    val onCancelTest: () -> Unit,
    val onChoose: (String) -> Unit,
    val onSources: () -> Unit,
    /** Time one exit per country - the button at the top. */
    val onTestAll: () -> Unit = {},
    /** Back from the favourites to everything - the foot of that list. */
    val onShowAll: () -> Unit = {},
    /** The relay is on: Testing servers dials from the server, and says so. */
    val relayOn: Boolean = false,
)

/**
 * A match score for the search box, standing in for fuse.js: the desktop
 * searches name, code and alias with a forgiving threshold. A prefix beats
 * a substring beats letters in order; nothing else matches.
 */
internal fun score(c: Country, q: String): Int? {
    if (q.isEmpty()) return 0
    val hay = listOf(c.name.lowercase(), c.code.lowercase()) + c.alias.map { it.lowercase() }
    var best: Int? = null
    for (h in hay) {
        val s = when {
            h == q -> 0
            h.startsWith(q) -> 1
            h.split(' ', '-').any { it.startsWith(q) } -> 2
            h.contains(q) -> 3
            q.length >= 3 && inOrder(h, q) -> 5
            else -> null
        }
        if (s != null && (best == null || s < best)) best = s
    }
    return best
}

private fun inOrder(h: String, q: String): Boolean {
    var i = 0
    for (ch in h) if (i < q.length && ch == q[i]) i++
    return i == q.length
}

/** Starred itself, or one of its cities is: either way it goes to the top. */
internal fun Country.starredIn(favourites: Set<String>) =
    code in favourites || cities.any { it.code in favourites }

/**
 * The desktop's order: starred first, then the ones that are not known dead,
 * then by the chosen measure.
 */
internal fun ordered(list: List<Country>, sort: Sort, favourites: Set<String>): List<Country> =
    list.sortedWith(
        compareBy<Country>({ !it.starredIn(favourites) }, { it.blocked })
            .then(when (sort) {
                Sort.PING -> compareBy<Country>({ it.ping == null }, { it.ping ?: 0 }, { it.name })
                Sort.LOAD -> compareBy<Country>({ it.lowestLoad == null }, { it.lowestLoad ?: 0 }, { it.name })
                Sort.NAME -> compareBy { it.name }
            }))

/**
 * A narrow row: a small screen, or a large font on an ordinary one - what
 * counts is how much text fits across. The flag, the gaps and the seats of
 * the three icons then give up some width to the name.
 */
private val LocalNarrow = staticCompositionLocalOf { false }

/** Whether the list has more than one provider's servers in it: how many columns their marks take. */
private val LocalMany = staticCompositionLocalOf { true }

/** The closest two scroll ticks may come: a fling past ten rows is a run of ticks, not a hum. */
private const val TICK_GAP_MS = 45L

/** How a row travels to its new place: quick to leave, soft to settle, no bounce. */
private val LAND_SPRING = androidx.compose.animation.core.spring<androidx.compose.ui.unit.IntOffset>(
    dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
    stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow)

@Composable
private fun narrowScreen(): Boolean {
    val density = LocalDensity.current
    val wide = with(density) { LocalWindowInfo.current.containerSize.width.toDp() }
    // Most phones are 360 to 412 wide, and at those the counts, the marks and
    // the three icons leave the name little more than a hundred.
    return wide.value / density.fontScale < 420f
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Picker(open: Boolean, m: PickerModel, onClose: () -> Unit) {
    var query by remember { mutableStateOf("") }
    // Bumped by tapping the sort that is already chosen: the way to put
    // times that came in since the list was laid out into their places.
    var resort by remember { mutableStateOf(0) }
    LaunchedEffect(open) {
        if (!open) query = ""
    }

    Sheet(open, "SABI-VPN network", "Choose an exit", onClose, scroll = false) {
        val q = query.trim().lowercase()
        // The order is laid out once - on opening, on a new sort or search,
        // and when a test run ends - and not again as single results arrive,
        // so a row never jumps out from under a finger. The end of a run is
        // the exception because it is the answer the run was for, and every
        // move is animated (animateItem). The core refreshes the times before
        // it marks the run over, so this lays out the new ones.
        val order = remember(open, m.sort, m.favourites, q, resort, m.countries.size, m.reach.running) {
            val hits = m.countries.mapNotNull { c -> score(c, q)?.let { c to it } }
            val laid = if (q.isEmpty()) ordered(hits.map { it.first }, m.sort, m.favourites)
                else hits.sortedBy { it.second }.map { it.first }
            laid.map { it.code to (it.tested > 0) }
        }
        val byCode = remember(m.countries) { m.countries.associateBy { it.code } }
        // A Testing servers run in progress: each country that answers comes
        // to the top as it lands and the ones before it step down, the way
        // the pin log took each new server in at its head. The rest keep the
        // order they were in until the run ends and the list sorts itself.
        val landing = m.reach.running && m.reach.code == "quick" && q.isEmpty() &&
            m.reach.landed.isNotEmpty()
        val live = if (landing) {
            val head = m.reach.landed.filter { it in byCode }
            head + order.map { it.first }.filter { it !in m.reach.landed }
        } else null
        val shown = live?.mapNotNull { byCode[it] } ?: order.mapNotNull { (code, _) -> byCode[code] }
        // Ping order is only honest about the countries that were timed; the
        // rest go below, under their own heading, in alphabetical order.
        val split = m.sort == Sort.PING && q.isEmpty() && live == null
        val timed = if (split) order.filter { it.second }.mapNotNull { byCode[it.first] } else shown
        val untimed = if (split) order.filterNot { it.second }.mapNotNull { byCode[it.first] }
            .sortedWith(compareBy<Country>({ !it.starredIn(m.favourites) }, { it.name })) else emptyList()
        val stale = split && untimed.any { it.ping != null }
        val expanded = remember { mutableStateMapOf<String, Boolean>() }
        val list = rememberLazyListState()
        // A light tick as each country passes the top of the list, the way
        // a picker wheel clicks under the thumb. Only while the list is being
        // moved - a finger or a fling, not a re-sort - only with haptics on
        // in Look and feel, and never closer together than a fast fling's
        // rows would make a buzz of it.
        val haptics = LocalHapticFeedback.current
        val buzz = LocalFeel.current.haptics
        LaunchedEffect(list, buzz) {
            if (!buzz) return@LaunchedEffect
            var last = 0L
            snapshotFlow { list.firstVisibleItemIndex }
                .drop(1)
                .collect {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (list.isScrollInProgress && now - last >= TICK_GAP_MS) {
                        last = now
                        haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                    }
                }
        }
        val quick = m.reach.code == "quick"

        Column(Modifier.padding(horizontal = 16.dp)) {
            Search(query) { query = it }
            Spacer(Modifier.height(12.dp))
            // The desktop's row of round tools under the search: the three
            // orders, and Test all at the end of the line.
            var tip by remember { mutableStateOf(false) }
            LaunchedEffect(tip) { if (tip) { kotlinx.coroutines.delay(5000); tip = false } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                SortChip(Glyph.gauge, "Fastest first", m.sort == Sort.PING) {
                    if (m.sort == Sort.PING) resort++ else m.onSort(Sort.PING)
                }
                SortChip(Glyph.layers, "Least loaded first", m.sort == Sort.LOAD) { m.onSort(Sort.LOAD) }
                SortChip(Glyph.az, "A to Z", m.sort == Sort.NAME) { m.onSort(Sort.NAME) }
                Spacer(Modifier.weight(1f))
                TestingPill(m.reach, onRun = { tip = false; m.onTestAll() }, onStop = m.onCancelTest,
                    onHold = { tip = true }, relay = m.relayOn)
            }
            val note = when {
                tip -> "Shows which servers are alive on your line. It signs in to nothing. " +
                    "For the real ping, press the bolt on a country."
                quick && m.reach.running -> stageNote(m.reach)
                stale -> "New times are in. Tap the gauge to put them in order."
                else -> sortNote(m)
            }
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    if (note.isNotEmpty()) Text(note, style = Type.rowNote, maxLines = 2,
                        modifier = Modifier.padding(start = 4.dp, top = 6.dp))
                }
            }
        }

        val narrow = narrowScreen()
        val many = remember(m.countries) {
            m.countries.flatMapTo(HashSet()) { c -> c.by.filterValues { it > 0 }.keys }.size > 1
        }
        CompositionLocalProvider(LocalNarrow provides narrow, LocalMany provides many) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = list,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = if (narrow) 8.dp else 16.dp, vertical = 4.dp)) {
            item(key = "head") {
                // EVERYTHING ▾ and the count: which pool the list is of, the
                // way to the other, and how many places are in it.
                SourceHead(m.sources.firstOrNull { it.key == m.source }?.name ?: "Everything",
                    when {
                        q.isNotEmpty() -> "${shown.size} found"
                        split -> "${timed.size} timed"
                        else -> "${shown.size}"
                    }, m.onSources)
            }
            if (shown.isEmpty()) {
                item(key = "none") {
                    Text("No country matches “$query”.", style = Type.body,
                        modifier = Modifier.fillMaxWidth().padding(24.dp))
                }
            }
            if (split && timed.isEmpty() && untimed.isNotEmpty()) {
                item(key = "none-timed") {
                    Text("Nothing timed yet. Test all puts a time on every country.", style = Type.small,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp))
                }
            }
            // Moved rather than redrawn: a row that changes place slides there,
            // which is what makes a landing or the closing sort readable.
            items(timed, key = { it.code }, contentType = { "country" }) { c ->
                Box(Modifier.animateItem(placementSpec = LAND_SPRING)) { CountryItem(c, m, expanded) }
            }
            if (untimed.isNotEmpty()) {
                item(key = "head-untimed") {
                    Box(Modifier.animateItem(placementSpec = LAND_SPRING)) { Heading("NOT TESTED YET", untimed.size) }
                }
                items(untimed, key = { it.code }, contentType = { "country" }) { c ->
                    Box(Modifier.animateItem(placementSpec = LAND_SPRING)) { CountryItem(c, m, expanded) }
                }
            }
            // The way back out of the favourites. The source chip does switch
            // it, but a list of two with nothing saying the rest is only
            // hidden reads as a list of two.
            if (m.source == "starred" && q.isEmpty()) {
                item(key = "fav-foot") { FavouritesFoot(m.onShowAll) }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
        }
    }
}

@Composable
private fun FavouritesFoot(onShowAll: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp)
            .clip(shape)
            .border(1.dp, Tone.control, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Only your favorites are shown.", style = Type.small, modifier = Modifier.weight(1f))
        Text("Show all locations", style = Type.strong.copy(fontSize = 13.sp, color = Tone.ok),
            modifier = Modifier.press(shape = RoundedCornerShape(8.dp), onClick = onShowAll)
                .padding(horizontal = 6.dp, vertical = 6.dp))
    }
}

@Composable
private fun CountryItem(c: Country, m: PickerModel, expanded: MutableMap<String, Boolean>) {
    val open = expanded[c.code] == true
    CountryCard(
        // Lit when the pick is anywhere inside it - a city or one server in
        // it as much as the country itself - so the list says where you are.
        c, starred = c.code in m.favourites,
        picked = m.picked != "auto" && countryOfPick(m.picked).lowercase() == c.code.lowercase(),
        reach = m.reach.takeIf { it.code == c.code },
        fresh = m.reach.takeIf { it.running && it.code == "quick" }?.landedMs?.get(c.code),
        newest = m.reach.running && m.reach.landed.firstOrNull() == c.code,
        expandable = c.count > 1 || c.cities.size > 1, expanded = open,
        onChoose = { m.onChoose(c.code) },
        onStar = { m.onStar(c.code) },
        onTest = { if (m.reach.running && m.reach.code == c.code) m.onCancelTest() else m.onTest(c.code) },
        onExpand = { expanded[c.code] = !open },
    ) {
        if (c.cities.size > 1) {
            // Starred cities first; the rest keep the order the core gave.
            for (city in c.cities.sortedBy { it.code !in m.favourites }) CityBlock(city, m)
        } else {
            ExitList(c.code, m)
        }
    }
}

@Composable
private fun Heading(text: String, n: Int) {
    Row(Modifier.padding(top = 18.dp, bottom = 8.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = Type.eyebrow)
        Spacer(Modifier.width(8.dp))
        Text(n.toString(), style = Type.eyebrow.copy(color = Tone.text))
    }
}

/** What a run is doing now, said by stage: a count that goes back to the start reads as stuck. */
internal fun stageNote(r: ReachRun): String = when {
    r.stopping -> "Stopping…"
    r.again > 0 -> "Asking ${r.again} that did not answer once more…"
    r.phase == "pinging" -> "Pinging ${r.done} of ${r.total}…"
    r.phase == "checking" -> "Checking ${r.done} of ${r.total}…"
    r.phase == "carrying" -> "Testing upload ${r.done} of ${r.total}…"
    r.login -> "Signing in ${r.done} of ${r.total}…"
    else -> "Handshake ${r.done} of ${r.total}…"
}

private fun sortNote(m: PickerModel): String {
    val tested = m.countries.any { it.tested > 0 }
    return when {
        m.reach.running -> stageNote(m.reach)
        m.reach.said.isNotEmpty() -> m.reach.said
        m.sort == Sort.PING && !tested -> "Nothing tested yet."
        m.sort == Sort.LOAD && m.countries.all { it.lowestLoad == null } ->
            "No load figures in these servers. Get Surfshark's list to have them."
        m.sort == Sort.PING -> "Times are from the last test."
        else -> ""
    }
}

@Composable
private fun Search(value: String, onChange: (String) -> Unit) {
    // The desktop's .rig: a jade light turning slowly round the field's edge,
    // two bright points going round it, and a soft glow spilling out under.
    val turn = rememberInfiniteTransition(label = "rig")
    val angle = turn.animateFloat(0f, 360f, infiniteRepeatable(tween(14000, easing = LinearEasing)), label = "angle")
    val lit by androidx.compose.animation.core.animateFloatAsState(if (value.isEmpty()) 0.7f else 1f,
        tween(900), label = "lit")
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .height(56.dp)
            .drawBehind { rig(angle.value, lit) }
            .clip(RoundedCornerShape(16.dp))
            .padding(start = 18.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Glyph.search, null, Modifier.size(20.dp), tint = Tone.ok)
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text("Search a country or city", style = Type.body.copy(fontSize = 16.5.sp,
                color = Tone.textOff))
            BasicTextField(value, onChange, singleLine = true,
                textStyle = Type.body.copy(fontSize = 16.sp, color = Tone.text),
                cursorBrush = SolidColor(Tone.ok), modifier = Modifier.fillMaxWidth())
        }
        if (value.isNotEmpty()) IconButton(Glyph.x, "Clear", { onChange("") }, size = 34.dp)
    }
}

/** The search field's light: a halo, a dark-jade face, and two bright points turning round its edge. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.rig(angle: Float, lit: Float) {
    val r = 16.dp.toPx()
    // The halo: a few widening rings of jade, faint, standing in for the blur.
    for (i in 1..5) {
        val g = i * 2.5f.dp.toPx()
        drawRoundRect(Tone.ok.copy(alpha = 0.035f * lit), topLeft = Offset(-g, -g * 0.8f),
            size = androidx.compose.ui.geometry.Size(size.width + 2 * g, size.height + 1.6f * g),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(r + g))
    }
    drawRoundRect(Color(0xFF0D1614), cornerRadius = androidx.compose.ui.geometry.CornerRadius(r))
    drawRoundRect(Tone.ok.copy(alpha = 0.06f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(r))
    val c = Offset(size.width / 2, size.height / 2)
    val shader = android.graphics.SweepGradient(c.x, c.y,
        intArrayOf(0x00000000, Tone.jadeDeep.toArgbInt(), 0x00000000, 0x00000000, Tone.ok.toArgbInt(), 0x00000000),
        floatArrayOf(0f, 0.05f, 0.38f, 0.5f, 0.6f, 0.87f))
    shader.setLocalMatrix(android.graphics.Matrix().apply { setRotate(angle, c.x, c.y) })
    drawRoundRect(androidx.compose.ui.graphics.ShaderBrush(shader), alpha = lit,
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(r),
        style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f.dp.toPx()))
    drawRoundRect(Tone.ok.copy(alpha = 0.16f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(r),
        style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
}

private fun Color.toArgbInt(): Int = android.graphics.Color.argb(
    (alpha * 255).toInt(), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())

/** An order, as the desktop's round tool: its mark, lit teal when it is the one in force. */
@Composable
private fun SortChip(icon: ImageVector, label: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .padding(end = 8.dp)
            .size(44.dp)
            .press(shape = CircleShape, sink = true,
                feel = androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick, onClick = onClick)
            .clip(CircleShape)
            // The ring is the lamp, and nothing is painted inside it.
            .border(1.dp, if (on) Tone.ok.copy(alpha = 0.6f) else Tone.wash.copy(alpha = 0.14f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, Modifier.size(18.dp), tint = if (on) Tone.ok else Tone.textMuted)
    }
}

/** EVERYTHING ▾ on the left - the pool, and the way to the other - and the count on the right. */
@Composable
private fun SourceHead(name: String, count: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.press(shape = RoundedCornerShape(8.dp), onClick = onClick).padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name.uppercase(), style = Type.cap.copy(fontSize = 12.sp, color = Tone.textOff), maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp))
            Icon(Glyph.chevDown, null, Modifier.padding(start = 6.dp).size(14.dp), tint = Tone.textOff)
        }
        Spacer(Modifier.weight(1f))
        Text(count, style = Type.cap.copy(fontFamily = com.sabi.vpn.ui.theme.Mono, fontSize = 12.sp,
            letterSpacing = 0.sp, color = Tone.textMuted), modifier = Modifier.padding(end = 4.dp))
    }
}

/** A round time, coloured by how good it is. */
internal fun pingTone(ms: Int) = when {
    ms < 150 -> Tone.ok
    ms < 300 -> Tone.work
    else -> Tone.fail
}

/**
 * One country as a card: its flag, its name over how its last test went, and
 * 10G and P2P where it has them; then how much is there ([Counts]) and who
 * runs it ([Providers]). Opening it lays its cities out inside.
 */
@Composable
private fun CountryCard(
    c: Country, starred: Boolean, picked: Boolean, reach: ReachRun?,
    expandable: Boolean, expanded: Boolean,
    onChoose: () -> Unit, onStar: () -> Unit, onTest: () -> Unit, onExpand: () -> Unit,
    /** The time this run has just found for it, while Testing servers runs. */
    fresh: Int? = null,
    /** It is the one that landed last, at the top of the list. */
    newest: Boolean = false,
    inside: @Composable () -> Unit,
) {
    val testing = reach?.running == true
    val shape = RoundedCornerShape(16.dp)
    // The row that has just landed warms in teal and settles, so the eye
    // finds what moved without the list blinking.
    val wash = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(fresh, newest) {
        if (newest && fresh != null) {
            wash.snapTo(1f)
            wash.animateTo(0f, androidx.compose.animation.core.tween(1200))
        }
    }
    val narrow = LocalNarrow.current
    val tenG = c.cities.any { (it.gbps ?: 0) >= 10 }
    val p2p = c.cities.any { it.p2p == true }
    // The desktop's row: no box of its own, a hairline under it, and the one
    // that is picked lit in teal.
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .clip(shape)
            .background(if (picked) Tone.ok.copy(alpha = 0.07f) else Color.Transparent)
            .background(Tone.ok.copy(alpha = 0.10f * wash.value))
            .border(1.dp, if (picked) Tone.ok.copy(alpha = 0.5f)
                else Tone.ok.copy(alpha = 0.45f * wash.value), shape)
            .alpha(if (c.blocked && fresh == null) 0.6f else 1f),
    ) {
        Row(
            Modifier.fillMaxWidth().tap(onClick = onChoose)
                .padding(start = if (narrow) 6.dp else 10.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Flag(c.code, if (narrow) 38.dp else 42.dp)
            Spacer(Modifier.width(if (narrow) 9.dp else 14.dp))
            Column(Modifier.weight(1f)) {
                // A long name steps down and may take a second line: "Bosnia and
                // Herzegovina" cut short is not a country.
                val long = c.name.length > 14
                Text(c.name, style = Type.strong.copy(fontWeight = FontWeight.W700,
                    fontSize = if (long && narrow) 13.5.sp else if (narrow) 15.5.sp else 16.5.sp,
                    lineHeight = if (long && narrow) 16.sp else 21.sp),
                    maxLines = if (long) 2 else 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(1.dp))
                FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
                    // How the last test went, and only that. How much is there
                    // stands in a column of its own: on this line, after a
                    // time, it was the part cut off.
                    val (say, tone) = when {
                        testing -> "Testing ${reach.done}/${reach.total}" to Tone.work
                        // Just answered in this run: its new time, over
                        // whatever the last run said about it.
                        fresh != null -> "● $fresh ms" to pingTone(fresh)
                        c.blocked -> "● Blocked" to Tone.fail
                        c.ping != null -> "● ${c.ping} ms" to pingTone(c.ping)
                        c.tested > 0 -> "Answered" to Tone.ok
                        else -> "Not tested" to null
                    }
                    Text(say, style = Type.small.copy(fontSize = 12.sp, lineHeight = 16.sp, color = tone ?: Tone.textOff,
                        fontWeight = if (tone == null) FontWeight.W400 else FontWeight.W700), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 8.dp))
                    if (tenG) Badge("10G", Tone.accent)
                    if (p2p) Badge("P2P", Tone.ok)
                }
            }
            Counts(if (c.cities.size > 1) c.cities.size else 0, c.count)
            Providers(c)
            val seat = if (narrow) 32.dp else 38.dp
            Bolt(testing, seat, onTest)
            Star(starred, seat, onStar)
            if (expandable) {
                LedButton(if (expanded) Glyph.minus else Glyph.plus, if (expanded) Led.MINUS else Led.PLUS,
                    if (expanded) "Hide exits" else "Show exits", onExpand,
                    tint = if (expanded) Tone.ok else Tone.textMuted, width = seat)
            } else {
                Spacer(Modifier.width(seat))
            }
        }
        AnimatedVisibility(expanded) {
            Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 10.dp)
                .clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.18f))
                .border(1.dp, Tone.line, RoundedCornerShape(14.dp))) {
                inside()
            }
        }
    }
    if (!picked) Box(Modifier.fillMaxWidth().padding(start = 66.dp).height(1.dp).background(Tone.line))
}

/**
 * How much a country has, one number over the other: its cities, then its
 * addresses, the desktop's row__counts. A country with one city is that city
 * and says only the second ([cities] 0). Read out, the words are whole.
 */
@Composable
private fun Counts(cities: Int, ips: Int) {
    val word = if (ips == 1) "IP" else "IPs"
    val num = Type.mono.copy(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.W600, color = Tone.textMuted)
    val unit = Type.small.copy(fontSize = 10.sp, lineHeight = 15.sp, color = Tone.textOff)
    Column(Modifier.padding(start = 6.dp).clearAndSetSemantics {
        contentDescription = (if (cities > 0) "$cities cities, " else "") + "$ips $word"
    }, horizontalAlignment = Alignment.End) {
        for ((n, w) in listOfNotNull((cities to "cty").takeIf { cities > 0 }, ips to word)) Row {
            Text("$n", style = num, maxLines = 1, modifier = Modifier.alignByBaseline())
            // One width whatever the word, so the numbers end on one line down the list.
            Box(Modifier.padding(start = 3.dp).alignByBaseline()) {
                Text("IPs", style = unit, maxLines = 1, modifier = Modifier.alpha(0f))
                Text(w, style = unit, maxLines = 1)
            }
        }
    }
}

/** The order the marks stand in, the desktop's. A provider this app has not been taught goes last. */
private val MARKS = listOf("surfshark", "windscribe", "nordvpn", "firefox", "proton")

/** Which marks a country shows, and how many more it has: four fit, and from five on it is three and a number. */
internal fun marksOf(by: Map<String, Int>): Pair<List<String>, Int> {
    val all = by.filterValues { it > 0 }.keys
        .sortedWith(compareBy({ MARKS.indexOf(it).let { i -> if (i < 0) MARKS.size else i } }, { it }))
    return if (all.size > 4) all.take(3) to all.size - 3 else all to 0
}

/** Who runs a country's servers: their own marks, two by two, in the height the row already has. */
@Composable
private fun Providers(c: Country) {
    val (shown, more) = marksOf(c.by)
    val columns = if (LocalMany.current) 2 else 1
    // Clear of the counts: closer, the numbers read as belonging to the first mark.
    Column(Modifier.padding(start = if (LocalNarrow.current) 13.dp else 18.dp, end = 2.dp).width((17 * columns + 2 * (columns - 1)).dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (line in (shown + if (more > 0) listOf("") else emptyList()).chunked(columns)) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for (p in line) Box(Modifier.size(17.dp), contentAlignment = Alignment.Center) {
                    if (p.isEmpty()) Text("+$more", style = Type.small.copy(fontSize = 10.sp, lineHeight = 12.sp,
                        fontWeight = FontWeight.W600, color = Tone.textMuted), maxLines = 1, softWrap = false,
                        modifier = Modifier.semantics { contentDescription = "$more more providers" })
                    else ProviderMark(p, Tally.of(c.by[p] ?: 0, c.byTested[p] ?: 0, c.byOk[p] ?: 0))
                }
            }
        }
    }
}

/** A small coloured word: 10G, P2P. */
@Composable
private fun Badge(text: String, color: Color) {
    // The word in its colour and nothing round it, like the provider's mark
    // beside it: a row of three boxed things read as buttons.
    Text(text, style = Type.eyebrow.copy(color = color, fontSize = 10.sp), maxLines = 1, softWrap = false,
        modifier = Modifier.padding(end = 7.dp))
}

@Composable
private fun Star(starred: Boolean, width: Dp, onClick: () -> Unit) =
    LedButton(if (starred) Glyph.starFilled else Glyph.star, Led.STAR, if (starred) "Unstar" else "Star", onClick,
        color = Tone.star, tint = if (starred) Tone.star else Tone.textOff, width = width)

/** Asks this row's servers. While it does, a light goes round the bolt's own outline. */
@Composable
private fun Bolt(testing: Boolean, width: Dp, onClick: () -> Unit) =
    LedButton(Glyph.bolt, Led.BOLT, if (testing) "Stop testing" else "Test these exits", onClick,
        running = testing, width = width)

/** The core's word for why an exit failed, said for a person. */
internal fun failReason(why: String): String = when {
    why.isEmpty() -> "It did not answer."
    // Answered the server, signed in, and then carried next to nothing up
    // from there: the line throttles some exits' upload (core carryPass).
    why.startsWith("throttled at your server") ->
        "Your server reaches it, but almost nothing gets through it from there - throttled. Pick another."
    why.startsWith("throttled") -> "It answers, but almost nothing gets through it - throttled. Pick another."
    why.contains("timeout", true) || why.contains("deadline", true) ->
        "It did not answer in time. It may be down, or blocked on this line."
    why.contains("refused", true) -> "It refused the connection."
    why.contains("407") || why.contains("auth", true) -> "It turned the account away."
    else -> why.replaceFirstChar { it.uppercase() }
}

/**
 * Who runs these exits, as the provider's own mark on its own - no capsule
 * round it, as the desktop's row__tag has it.
 */
@Composable
internal fun ProviderTag(provider: String, tally: Tally = Tally.UNTESTED) {
    Box(
        Modifier.padding(end = 6.dp).size(18.dp),
        contentAlignment = Alignment.Center,
    ) { ProviderMark(provider, tally) }
}

/** How a provider's servers did here, the desktop's data-state (providerTag in app.js). */
internal enum class Tally {
    UNTESTED, OK, SOME, BLOCKED;

    companion object {
        /** [ok] of the [tested] answered, out of [count]. Blocked only once every one has been asked. */
        fun of(count: Int, tested: Int, ok: Int) = when {
            tested <= 0 -> UNTESTED
            ok >= tested -> OK
            ok > 0 || tested < count -> SOME
            else -> BLOCKED
        }
    }
}

/**
 * The mark in one colour, and never the brand's: down a list of ninety rows
 * those were louder than the flags. Its shape says who; the colour is left to
 * say how it did, and is a dim grey until it has been asked.
 */
@Composable
private fun ProviderMark(provider: String, tally: Tally) {
    val c = when (tally) {
        Tally.UNTESTED -> Tone.textOff
        Tally.OK -> Tone.ok
        Tally.SOME -> Tone.work
        Tally.BLOCKED -> Tone.fail
    }
    when (provider) {
        "windscribe" -> Icon(Glyph.windscribe, "Windscribe", Modifier.size(17.dp), tint = c)
        "surfshark" -> Icon(Glyph.surfshark, "Surfshark", Modifier.size(17.dp), tint = c)
        "nordvpn" -> Icon(Glyph.nordvpn, "NordVPN", Modifier.size(17.dp), tint = c)
        "firefox" -> Icon(Glyph.firefox, "Firefox VPN", Modifier.size(17.dp), tint = c)
        "proton" -> Icon(Glyph.proton, "Proton VPN", Modifier.size(16.dp), tint = c)
        else -> Text(provider.take(1).uppercase(),
            style = Type.mono.copy(fontSize = 10.sp, color = c, fontWeight = FontWeight.Medium))
    }
}

/**
 * A city inside its country, the desktop's `.row--city`: a dot for how its
 * last test went, the name over its marks and count, its time in the middle
 * of the row, and the same rail the country has - test just this city, star
 * it, open its servers. The test here times this city's servers alone.
 */
@Composable
private fun CityBlock(city: City, m: PickerModel) {
    var open by remember { mutableStateOf(false) }
    val testing = m.reach.running && m.reach.code == city.code
    val starred = city.code in m.favourites
    val picked = m.picked == city.code
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (picked) Tone.ok.copy(alpha = 0.08f) else Color.Transparent)
            .tap { m.onChoose(city.code) }
            .padding(start = 16.dp, end = 2.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(when {
            city.tested > 0 && city.ok == 0 -> Tone.fail
            city.ping != null -> pingTone(city.ping)
            city.ok > 0 -> Tone.ok
            else -> Tone.wash.copy(alpha = 0.22f)
        }))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(city.name.ifEmpty { city.code }, style = Type.strong.copy(fontSize = 15.sp,
                    fontWeight = FontWeight.W600), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                if (city.nick.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(city.nick, style = Type.small.copy(color = Tone.textOff), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                }
            }
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                for ((provider, n) in city.by.toSortedMap()) if (n > 0) ProviderTag(provider)
                if ((city.gbps ?: 0) >= 10) Badge("10G", Tone.accent)
                if (city.p2p == true) Badge("P2P", Tone.ok)
                Text(buildString {
                    append("${city.count} IP${if (city.count == 1) "" else "s"}")
                    if (city.load != null) append(" · ${city.load}%")
                }, style = Type.mono.copy(fontSize = 12.sp, color = Tone.textOff), maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }
        // Its time, or how far its own test has got.
        if (testing) {
            Text("${m.reach.done}/${m.reach.total}", style = Type.strong.copy(fontSize = 13.sp, color = Tone.work),
                modifier = Modifier.padding(start = 6.dp, end = 2.dp))
        } else {
            CityPing(city)
        }
        val seat = if (LocalNarrow.current) 32.dp else 38.dp
        Bolt(testing, seat) { if (testing) m.onCancelTest() else m.onTest(city.code) }
        Star(starred, seat) { m.onStar(city.code) }
        val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, tween(220), label = "chev")
        Box(Modifier.graphicsLayer { rotationZ = turn }) {
            LedButton(Glyph.chevDown, Led.CHEVRON, if (open) "Hide servers" else "Show servers", { open = !open },
                width = seat, tint = if (open) Tone.ok else Tone.textMuted)
        }
    }
    AnimatedVisibility(open) { Column(Modifier.padding(start = 22.dp)) { ExitList(city.code, m) } }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Tone.line))
}

/** A city's best time on the right of its row, or that nothing answered. */
@Composable
private fun CityPing(city: City) {
    val (say, c) = when {
        city.tested > 0 && city.ok == 0 -> "blocked" to Tone.fail
        city.ping != null -> "${city.ping} ms" to pingTone(city.ping)
        else -> return
    }
    Text(say, style = Type.strong.copy(fontSize = 13.sp, color = c), maxLines = 1,
        modifier = Modifier.padding(end = 4.dp))
}

/** The individual exits behind a row, fetched when it opens. */
@Composable
private fun ExitList(code: String, m: PickerModel) {
    var exits by remember(code) { mutableStateOf<List<Exit>?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(code, m.countries) { scope.launch { exits = m.exitsIn(code) } }
    val got = exits
    when {
        got == null -> Text("Reading…", style = Type.small, modifier = Modifier.padding(16.dp))
        got.isEmpty() -> Text("No exits here.", style = Type.small, modifier = Modifier.padding(16.dp))
        else -> Column {
            for (e in got) ExitRow(e, m.picked == "file:${e.file}") { m.onChoose("file:${e.file}") }
        }
    }
}

@Composable
private fun ExitRow(e: Exit, picked: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (picked) Tone.ok.copy(alpha = 0.07f) else Color.Transparent)
            .tap(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ProviderTag(e.provider, when (e.ok) { null -> Tally.UNTESTED; true -> Tally.OK; false -> Tally.BLOCKED })
        Spacer(Modifier.width(6.dp))
        // The city is the name; the server's number and address are what
        // tell two exits in it apart.
        val number = serverNumber(e.host.ifEmpty { e.file })
        // One of Proton's machines has several exits, told apart by port.
        val ip = if (e.provider == "proton") "${e.ip}:${exitPort(e.file)}" else e.ip
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(e.cityName.ifEmpty { e.host.ifEmpty { e.file } }, style = Type.strong.copy(fontSize = 14.sp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (e.nick.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(e.nick, style = Type.small.copy(color = Tone.textOff), maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
            }
            Text(listOfNotNull(number ?: e.host.ifEmpty { null }, ip.ifEmpty { null }).joinToString(" · "),
                style = Type.mono.copy(color = Tone.textOff), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when {
            e.ok == true && e.ms != null -> Pill("${e.ms} ms", color = pingTone(e.ms))
            // A red mark where the time would be; the reason is behind it.
            e.ok == false -> InfoTip(failReason(e.why), icon = Glyph.alert, tint = Tone.fail,
                label = "Why it failed")
        }
    }
}

/** Which pool to connect out of: Everything, or only the starred places. */
@Composable
fun SourceSheet(
    open: Boolean, sources: List<Source>, source: String,
    onPick: (String) -> Unit, onImport: () -> Unit, onClose: () -> Unit,
) {
    Sheet(open, "Where the list comes from", "Servers", onClose) {
        Spacer(Modifier.height(4.dp))
        for (s in sources) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (s.key == source) Tone.ok.copy(alpha = 0.08f) else Tone.surface)
                    .border(1.dp, if (s.key == source) Tone.ok.copy(alpha = 0.4f) else Tone.divider,
                        RoundedCornerShape(14.dp))
                    .tap { onPick(s.key) }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(s.name, style = Type.strong)
                    Text(s.note, style = Type.small)
                }
                Text(s.count.toString(), style = Type.mono.copy(color = Tone.textMuted))
            }
        }
        if (sources.isEmpty()) Text("Nothing has been read yet.", style = Type.body)
        ButtonRow {
            Btn("Import a folder…", onImport, icon = Glyph.folder)
            InfoTip("A picked folder is copied into the app's own; the copy is what is read.")
        }
    }
}
