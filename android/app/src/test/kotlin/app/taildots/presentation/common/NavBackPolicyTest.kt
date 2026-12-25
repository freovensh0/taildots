package app.taildots.presentation.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavBackPolicyTest {

    @Test
    fun routesEncodeDetailNodes() {
        assertEquals("device/peer-1", NavRoutes.deviceDetail("peer-1"))
        assertTrue(NavRoutes.isDetailRoute("device/peer-1"))
        assertFalse(NavRoutes.isDetailRoute("devices"))
        assertFalse(NavRoutes.isDetailRoute(null))
        assertTrue(NavRoutes.isDetailRoute(NavRoutes.VPN))
    }

    @Test
    fun unknownTabsFallBackToDevices() {
        assertEquals(NavRoutes.DEVICES, NavRoutes.rootTabFor(null))
        assertEquals(NavRoutes.DEVICES, NavRoutes.rootTabFor("unknown"))
        assertEquals(NavRoutes.SEND, NavRoutes.rootTabFor(NavRoutes.SEND))
        assertEquals(NavRoutes.INBOX, NavRoutes.rootTabFor(NavRoutes.INBOX))
        assertEquals(NavRoutes.SETTINGS, NavRoutes.rootTabFor(NavRoutes.SETTINGS))
        assertEquals(NavRoutes.DEVICES, NavRoutes.rootTabFor(NavRoutes.VPN))
    }

    @Test
    fun backPopsDetailGoesToDevicesFromTabsAndExitsAtRoot() {
        assertEquals(BackAction.PopDetail, NavBackPolicy.decide("device/peer-1"))
        assertEquals(BackAction.PopDetail, NavBackPolicy.decide(NavRoutes.VPN))
        assertEquals(BackAction.ExitApp, NavBackPolicy.decide(NavRoutes.DEVICES))
        assertEquals(BackAction.GoToDevices, NavBackPolicy.decide(NavRoutes.SEND))
        assertEquals(BackAction.GoToDevices, NavBackPolicy.decide(NavRoutes.INBOX))
        assertEquals(BackAction.GoToDevices, NavBackPolicy.decide(NavRoutes.SETTINGS))
        assertEquals(BackAction.GoToDevices, NavBackPolicy.decide(null))
        assertEquals(BackAction.GoToDevices, NavBackPolicy.decide("other"))
    }
}
