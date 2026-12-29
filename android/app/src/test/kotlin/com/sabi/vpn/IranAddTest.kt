package com.sabi.vpn

import com.sabi.vpn.data.iranAdded
import com.sabi.vpn.data.isRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IranAddTest {

    @Test
    fun whatWentInIsNamedAndWhatCouldNotStaysInTheField() {
        val got = iranAdded(listOf("my-shop.example", "9.9.9.0/24"), emptyList(),
            listOf("digikala.ir" to "ir"), listOf("-bad.com"))
        assertFalse(got.said.ok)
        assertEquals("Not a domain, an IPv4 address or a range: -bad.com. " +
            "Added my-shop.example, 9.9.9.0/24. digikala.ir is on the list already, under ir.", got.said.text)
        assertEquals("-bad.com", got.left)
        assertEquals(listOf("my-shop.example", "9.9.9.0/24"), got.lines)
    }

    @Test
    fun alreadyThereIsNotAnError() {
        val got = iranAdded(emptyList(), emptyList(), listOf("digikala.com" to "digikala.com"), emptyList())
        assertTrue(got.said.ok)
        assertEquals("digikala.com is on the list already.", got.said.text)
        assertTrue(got.lines.isEmpty() && got.left.isEmpty())
    }

    @Test
    fun aRangeIsToldFromAName() {
        assertTrue(isRange("5.160.0.0/16") && isRange("9.9.9.9"))
        assertFalse(isRange("digikala.com") || isRange("1.2.3.4.example") || isRange("ir"))
    }
}
