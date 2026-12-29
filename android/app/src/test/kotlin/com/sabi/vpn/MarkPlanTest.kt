package com.sabi.vpn.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the GitHub mark is in the line over the orb, and which way it comes and goes. */
class MarkPlanTest {
    private var now = 1_000_000L
    private val plan = MarkPlan("FINDING AN EXIT", false)
    private val seen = ArrayList<String>()

    /** [ms] of frames, with a reading of [rate] each second. What it showed, each time that changed. */
    private fun run(ms: Long, rate: Long? = null, unseen: Boolean = false): List<String> {
        seen.clear()
        val from = now
        while (now < from + ms) {
            if (rate != null && (now - from) % 1000 < 20) plan.feed(rate, now)
            plan.step(now, unseen)
            val s = (if (plan.mark) "mark" else "word") + (plan.way?.let { " $it" } ?: "")
            if (seen.lastOrNull() != s) seen += s
            now += 20
        }
        return seen.toList()
    }

    private fun connect() = plan.say("RELAYING", true, now)

    @Test fun `connecting shows it for three seconds, by mercury both ways`() {
        connect()
        assertEquals(listOf("word"), run(900))
        assertEquals(listOf("mark MERCURY", "mark"), run(1500 + 2800, 20_000))
        assertEquals(listOf("mark", "word MERCURY", "word"), run(3000, 20_000))
        assertNull(plan.wake(now))
        assertFalse(plan.moving(now))
    }

    @Test fun `a fast download shows it until it calms, by decode`() {
        connect(); run(8000, 20_000)
        assertEquals(listOf("word"), run(980, 5_000_000))          // one reading is not a download
        assertEquals(listOf("mark DECODE", "mark"), run(6000, 5_000_000).filter { it != "word" })
        assertTrue(plan.flowing)
        assertEquals(listOf("mark"), run(1900, 1000))
        // Readings all alike reach the app as one; it calms all the same.
        assertEquals(listOf("mark", "word DECODE", "word"), run(1500))
        assertFalse(plan.flowing)
    }

    @Test fun `a rate between the two speeds changes nothing`() {
        connect(); run(8000, 20_000)
        assertEquals(listOf("word"), run(5000, 600_000))
        run(4000, 5_000_000)
        assertEquals(listOf("mark"), run(8000, 600_000))
    }

    @Test fun `a download from the start comes by mercury and leaves by decode`() {
        connect()
        assertEquals(listOf("word", "mark MERCURY", "mark"), run(9000, 5_000_000))
        assertEquals(listOf("mark", "word DECODE", "word"), run(5000, 1000))
    }

    @Test fun `disconnecting midway leaves at once`() {
        connect(); run(1500, 5_000_000)
        plan.say("SECURE RELAY", false, now)
        assertEquals(listOf("word"), run(9000))
        assertEquals("SECURE RELAY", plan.word)
    }

    @Test fun `unseen it changes without a motion, and hours later there is no greeting`() {
        connect()
        assertEquals(listOf("word", "mark", "word"), run(6000, unseen = true))
        plan.say("FINDING AN EXIT", false, now); connect()
        now += 3_600_000
        assertEquals(listOf("word"), run(5000))
    }

    @Test fun `opened while already connected it does not greet`() {
        val open = MarkPlan("RELAYING", true)
        open.say("RELAYING", true, now)
        open.step(now + 2000, false)
        assertFalse(open.mark)
        assertNull(open.wake(now))
    }
}
