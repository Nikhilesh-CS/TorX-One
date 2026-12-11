package com.torxone.app.transport.tor

import org.junit.Assert.*
import org.junit.Test

class TorNetworkProfileTest {
    @Test fun selectsIpv6OnlyWhenIpv6RouteExistsWithoutIpv4() {
        assertEquals(TorIpMode.IPV6_ONLY, TorNetworkProfile.selectMode(hasGlobalOrDefaultIpv4 = false, hasGlobalOrDefaultIpv6 = true))
        assertEquals(TorIpMode.DUAL_STACK, TorNetworkProfile.selectMode(hasGlobalOrDefaultIpv4 = true, hasGlobalOrDefaultIpv6 = true))
        assertEquals(TorIpMode.DUAL_STACK, TorNetworkProfile.selectMode(hasGlobalOrDefaultIpv4 = true, hasGlobalOrDefaultIpv6 = false))
        assertEquals(TorIpMode.DUAL_STACK, TorNetworkProfile.selectMode(hasGlobalOrDefaultIpv4 = false, hasGlobalOrDefaultIpv6 = false))
    }

    @Test fun generatesExpectedTorrcOptionsForBothModes() {
        val ipv6Only = TorNetworkProfile.torrcOptions(TorIpMode.IPV6_ONLY)
        assertTrue("ClientUseIPv6 1" in ipv6Only)
        assertTrue("ClientUseIPv4 0" in ipv6Only)
        assertTrue("ClientPreferIPv6ORPort 1" in ipv6Only)

        val dualStack = TorNetworkProfile.torrcOptions(TorIpMode.DUAL_STACK)
        assertTrue("ClientUseIPv6 1" in dualStack)
        assertTrue("ClientUseIPv4 1" in dualStack)
        assertTrue("ClientPreferIPv6ORPort auto" in dualStack)
    }
}
