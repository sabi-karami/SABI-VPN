package com.sabi.vpn

import com.sabi.vpn.ui.failureSaid
import com.sabi.vpn.ui.retrySaid
import com.sabi.vpn.ui.turnedAwaySaid
import com.sabi.vpn.ui.turnedAwayUntil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FailureTest {

    @Test
    fun oneReasonFromEveryServerIsSaidAsWhatToDo() {
        fun said(why: String) = failureSaid(why, "de", mapOf("de" to "Germany"))
        assertTrue(said("all-refused: 9 no internet").startsWith("This phone has no internet"))
        assertTrue(said("all-refused: 1 answered 403").startsWith("The server answered 403"))
        assertTrue(said("all-refused: 6 timed out").contains("may be blocking them"))
        // Different reasons are about no one thing: counted, as they were.
        assertEquals("No Germany server accepted just now (6 timed out, 2 hung up). Try again, or let " +
            "it take whichever answers first.", said("all-refused: 6 timed out, 2 hung up"))
        assertTrue(said("all-refused").startsWith("No Germany server accepted just now. "))
    }

    @Test
    fun aUsedUpMonthIsSaidInWindscribesTermsNotAsAPassword() {
        val why = "windscribe-limit: This Windscribe account has used up its free data " +
            "for the month - 10 of 10 GB, so every server turns it away until it resets on 20 Dec 2026."
        val said = failureSaid(why, "de", emptyMap())
        assertTrue(said, said.startsWith("This Windscribe account has used up its free data"))
        assertTrue(said, !said.contains("manual-setup"))
    }

    @Test
    fun anEmptyLimitStillSaysWhatKindOfFailureItIs() {
        assertEquals("This Windscribe account has used up what it is allowed.",
            failureSaid("windscribe-limit", "de", emptyMap()))
    }

    @Test
    fun aRefusedWindscribeAccountIsToldToSignInAgainNotToFindAManualSetupPage() {
        val said = failureSaid("credentials-refused: 5 of 6 Windscribe exits turned this account away",
            "auto", emptyMap())
        assertTrue(said, said.startsWith("5 of 6 Windscribe exits turned this account away"))
        assertTrue(said, said.contains("Sign in to it again"))
        assertTrue(said, !said.contains("manual-setup"))
    }

    @Test
    fun aPlaceThatRefusedSaysTheAccountIsFine() {
        val said = failureSaid("place-refused: 7 of 7 exits here turned this account away",
            "de", mapOf("de" to "Germany"))
        assertTrue(said, said.contains("account is fine"))
    }

    @Test
    fun aPlainRefusalStillPointsAtTheCredential() {
        val said = failureSaid("credentials-refused: 6 of 6 exits turned this account away",
            "de", emptyMap())
        assertTrue(said, said.contains("manual-setup"))
    }

    @Test
    fun oneNordServerRefusingIsAWaitNotTryAgain() {
        val why = "turned-away: 1 of 1 NordVPN exits refused this account; until 1800000240"
        val said = failureSaid(why, "file:x", emptyMap())
        assertTrue(said, said.startsWith("NordVPN turned your account away for now"))
        assertEquals(1800000240L, turnedAwayUntil(why))
        assertEquals("Try again in 3:58", retrySaid(1800000240L, 1800000002L))
        assertEquals("You can try again now", retrySaid(1800000240L, 1800000240L))
        // Pressed again meanwhile: nobody was asked, and it still says who.
        assertTrue(failureSaid("turned-away: NordVPN exits refused this account a moment ago; until 5",
            "auto", emptyMap()).startsWith("NordVPN turned"))
    }

    @Test
    fun aRefusalWithNoKnownWaitCountsDownToNothing() {
        val why = "turned-away: 1 of 1 Surfshark exits refused this account"
        assertEquals(0L, turnedAwayUntil(why))
        assertEquals("", retrySaid(0L, 1800000000L))
        assertEquals("Surfshark turned your account away.", turnedAwaySaid(why))
        assertTrue(failureSaid(why, "de", emptyMap()).contains("on this server"))
    }

    @Test
    fun aRefusedNordAccountIsNotSentToAManualSetupPage() {
        val said = failureSaid("credentials-refused: 5 of 5 NordVPN exits turned this account away",
            "de", emptyMap())
        assertTrue(said, said.contains("few minutes") && !said.contains("manual-setup"))
    }
}
