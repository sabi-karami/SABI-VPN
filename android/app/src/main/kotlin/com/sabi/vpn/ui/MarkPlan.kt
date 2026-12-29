package com.sabi.vpn.ui

/**
 * When the line over the orb says what the relay is doing, and when it shows
 * the GitHub mark instead: for three seconds once a connection is up, and for
 * as long as something is coming down fast. The desktop's `app/ui/mark.js`;
 * a time or a speed changed here is changed there too.
 *
 * It keeps no clock of its own: whoever draws it says what time it is, in
 * milliseconds. [MarkLine] draws it.
 */
internal class MarkPlan(word: String, on: Boolean) {
    /** MERCURY: the letters run into a drop the mark opens in. DECODE: it is read out of noise. */
    enum class Way { MERCURY, DECODE }

    private enum class Greeting { NONE, DUE, UP }

    var word = word
        private set
    /** When the word last changed: it rises into place from then. */
    var wordAt = LONG_AGO
        private set
    /** Whether the mark is what is there, or what is being brought. */
    var mark = false
        private set
    /** The motion under way, and when it began. */
    var way: Way? = null
        private set
    var since = 0L
        private set
    /** Light runs in along both rules while a download lasts. */
    var flowing = false
        private set
    var flowAt = LONG_AGO
        private set

    private var on = on
    private var greeting = Greeting.NONE
    private var greetAt = 0L
    private var fast = false
    private var over = 0
    private var calmAt = 0L
    /** The way the mark came in; it leaves the same way. */
    private var came = Way.DECODE

    /** What the line says, and whether it is connected. */
    fun say(next: String, up: Boolean, now: Long) {
        val was = on
        on = up
        if (next != word) {
            word = next
            wordAt = now
            mark = false
            way = null
            greeting = Greeting.NONE
        }
        if (!on) { fast = false; over = 0; calmAt = 0; greeting = Greeting.NONE }
        if (on && !was) { greeting = Greeting.DUE; greetAt = now + WAIT }
    }

    /** The download rate, bytes a second, each time it is read. */
    fun feed(rate: Long, now: Long) {
        if (!on) return
        over = if (rate >= FAST) over + 1 else 0
        if (over >= FAST_FOR) fast = true
        // By the clock and not by counting: two readings alike come as one here.
        if (rate >= CALM) calmAt = 0 else if (calmAt == 0L) calmAt = now
    }

    /** Bring the line to what it should be at [now]. [unseen]: with nobody looking, or no motion wanted. */
    fun step(now: Long, unseen: Boolean) {
        if (fast && calmAt != 0L && now - calmAt >= CALM_FOR) fast = false
        way?.let { if (unseen || now - since >= lasts(it, mark)) { way = null; landed(now) } }
        // Not hours later, when the app is opened again.
        if (greeting == Greeting.DUE && now >= greetAt) {
            greeting = if (now - greetAt < STAY) Greeting.UP else Greeting.NONE
            greetAt = Long.MAX_VALUE
        }
        if (greeting == Greeting.UP && now >= greetAt) {
            greeting = Greeting.NONE
            // A download that kept it here takes it over, and sees it off.
            if (fast) came = Way.DECODE
        }
        val lit = fast && on && !unseen
        if (lit != flowing) { flowing = lit; flowAt = now }
        if (way != null) return
        val want = greeting == Greeting.UP || (fast && greeting != Greeting.DUE)
        if (want == mark) return
        if (want) came = if (greeting == Greeting.UP) Way.MERCURY else Way.DECODE
        mark = want
        if (unseen) landed(now) else { way = came; since = now }
    }

    /** The mark is up: its three seconds start now, not when it set out. */
    private fun landed(now: Long) {
        if (greeting == Greeting.UP && mark) greetAt = now + STAY
    }

    /** Whether the next frame is unlike this one. */
    fun moving(now: Long) = way != null || flowing || now - flowAt < FLOW_FADE || now - wordAt < RISE

    /** With nothing moving, how long until something is due; null for nothing. */
    fun wake(now: Long): Long? = listOfNotNull(
        greetAt.takeIf { greeting != Greeting.NONE && it != Long.MAX_VALUE },
        (calmAt + CALM_FOR).takeIf { fast && calmAt != 0L },
    ).minOrNull()?.let { (it - now).coerceAtLeast(1) }

    companion object {
        const val WAIT = 900L        // RELAYING is read first
        const val STAY = 3000L       // then the mark, whole, this long
        // Two speeds apart, so a rate that wanders about one of them does not
        // have the line changing back and forth.
        const val FAST = 1024L * 1024
        const val FAST_FOR = 2       // readings, one a second
        const val CALM = 256L * 1024
        const val CALM_FOR = 2000L   // from the first calm reading to the third
        const val RISE = 380L
        const val FLOW_FADE = 300L
        private const val LONG_AGO = -100_000L

        /** How long a motion takes, in or out. */
        fun lasts(way: Way, into: Boolean) = when (way) {
            Way.MERCURY -> if (into) 1370L else 1630L
            Way.DECODE -> if (into) 1200L else 1060L
        }
    }
}
