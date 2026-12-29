package com.sabi.vpn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceTest {
    @Test fun aPhoneIsNotATelevision() =
        assertFalse(Device.isTv(leanback = false, fire = false, television = false, touch = true))

    @Test fun anyOneMarkIsEnough() {
        assertTrue(Device.isTv(leanback = true, fire = false, television = false, touch = true))
        assertTrue(Device.isTv(leanback = false, fire = true, television = false, touch = true))
        assertTrue(Device.isTv(leanback = false, fire = false, television = true, touch = true))
    }

    /** TV layout is offered to a box that says it is a tablet, and never to a phone. */
    @Test fun aPhoneIsNotOfferedTheTvLayout() {
        assertTrue(Device.mayBeBox(cable = true, telephone = false))
        assertFalse(Device.mayBeBox(cable = false, telephone = true))
        assertFalse(Device.mayBeBox(cable = true, telephone = true))
        assertFalse(Device.mayBeBox(cable = false, telephone = false))
    }

    /** A cheap box that carries no television mark, and no touch screen either. */
    @Test fun nothingToTouchIsATelevision() =
        assertTrue(Device.isTv(leanback = false, fire = false, television = false, touch = false))
}
