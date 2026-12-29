package com.sabi.vpn

import com.sabi.vpn.ui.holdsOldCode
import com.sabi.vpn.ui.signedInAt
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the sign-in window may be moved to a new login code. */
class SurfsharkLoginTest {
    private val page = "https://my.surfshark.com/account/login-code"

    @Test
    fun theCodePageWithACodeThatRanOutIsMoved() {
        assertTrue(holdsOldCode("$page?code=OLD111", "NEW999"))
        assertTrue(holdsOldCode(page, "NEW999"))
    }

    @Test
    fun aPageHoldingTheNewCodeIsLeft() = assertFalse(holdsOldCode("$page?code=NEW999", "NEW999"))

    @Test
    fun onlyAPagePastTheLoginIsAsked() {
        assertTrue(signedInAt("$page?code=OLD111"))
        assertTrue(signedInAt("https://my.surfshark.com/home/dashboard"))
        assertFalse(signedInAt("https://my.surfshark.com/auth/login?referrer=%2Faccount%2Flogin-code"))
        assertFalse(signedInAt("https://my.surfshark.com.example.test/account/x"))
        assertFalse(signedInAt(""))
    }

    @Test
    fun somebodySigningInIsNotInterrupted() {
        // The login carries the way back to the code page in its own address.
        assertFalse(holdsOldCode(
            "https://my.surfshark.com/auth/login?code=OLD111&referrer=%2Faccount%2Flogin-code", "NEW999"))
        assertFalse(holdsOldCode("", "NEW999"))
    }
}
