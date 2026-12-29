package com.sabi.vpn.ui

import android.webkit.WebView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.sabi.vpn.ui.theme.Shape
import com.sabi.vpn.ui.theme.Tone

// What the provider sign-ins that are a web page in a sheet have in common -
// Surfshark's, NordVPN's and Firefox's: how the page arrives, the bar and the
// line over it. What each one watches for is its own file's.

/** What to do on a line that does not reach a provider: what works there, and what that opens. */
internal const val FIREFOX_FIRST = "Add a Firefox VPN account first: it signs in on a filtered line, and " +
    "SABI-VPN then opens this page by way of it. Or connect SABI-VPN, then reopen the sign-in."

/** How long a page that has started to draw is given to finish loading. */
private const val PATIENCE_MS = 1200L

/** And one that is only checking the browser, before it is shown after all. */
private const val CHECKING_MS = 5000L

/** How long the page takes to come in. */
private const val ARRIVE_MS = 380

/**
 * When a page is fit to be seen. A web page starts out as a blank sheet, so it
 * is kept back until it has loaded, or has been drawing for a moment: on a
 * slow line the last picture can be long after the form. Once shown it stays,
 * so going from the email to the password does not blink.
 *
 * [checking] is the title of a page that only looks the browser over and then
 * gives way to the real one. It stays behind the spinner, or the real page
 * would replace it in one white frame - but not for long, in case it wants
 * something of the person.
 */
internal class Arrival(private val checking: String? = null) {
    var shown by mutableStateOf(false)
        private set
    private var broken = false
    private var page = 0

    fun started() { broken = false; page++ }

    /** It did not load: the browser's own error page is not worth showing. */
    fun broke() { broken = true }

    fun finished(view: WebView?) {
        if (!broken && (checking == null || view?.title != checking)) shown = true
    }

    fun drawing(view: WebView?) {
        val now = page
        view?.postDelayed({ if (page == now) finished(view) }, PATIENCE_MS)
        if (checking != null) view?.postDelayed({ if (page == now && !broken) shown = true }, CHECKING_MS)
    }
}

/** The thread of work under the sheet's bar, fading rather than blinking. */
@Composable
internal fun SignInBar(loading: Boolean, color: Color) {
    val alpha by animateFloatAsState(if (loading) 1f else 0f,
        tween(Shape.FADE_MS * 2, easing = Shape.ease), label = "bar")
    // Its height is kept when it goes, so the page under it does not jump.
    Box(Modifier.fillMaxWidth().height(2.dp)) {
        if (alpha > 0.01f) LinearProgressIndicator(
            Modifier.fillMaxSize().alpha(alpha), color = color, trackColor = Tone.card)
    }
}

/** One line under the bar, null for none: slides in, and fades out whole. */
@Composable
internal fun SignInNote(text: String?, bad: Boolean) {
    // What was last said, for the way out, when there is nothing to say.
    val last = remember { arrayOf("" to false) }
    if (text != null) last[0] = text to bad
    AnimatedVisibility(
        visible = text != null,
        enter = fadeIn(tween(Shape.ENTER_MS, easing = Shape.ease)) +
            slideInVertically(tween(Shape.ENTER_MS, easing = Shape.ease)) { -it / 3 },
        exit = fadeOut(tween(Shape.FADE_MS)),
    ) {
        val (said, wrong) = last[0]
        SaidLine(said, bad = wrong, modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
    }
}

/**
 * The page and the spinner that stands in for it, crossing over as the page
 * arrives. [page] is given the modifier its WebView takes; [waiting] is false
 * once there is nothing more to wait for. Shortened by the keyboard, or the
 * field being typed in sits under it.
 */
@Composable
internal fun SignInPage(
    arrival: Arrival, waiting: Boolean, color: Color, page: @Composable (Modifier) -> Unit,
) {
    // Not Shape.ease: it is made for a short travel and is nearly there in its
    // first frame, which for a whole white page on black is a flash.
    val fade by animateFloatAsState(if (arrival.shown) 1f else 0f,
        tween(ARRIVE_MS, easing = FastOutSlowInEasing), label = "page")
    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.Center) {
        page(Modifier.fillMaxSize().alpha(fade))
        if (waiting && fade < 0.99f) CircularProgressIndicator(Modifier.alpha(1f - fade), color = color)
    }
}
