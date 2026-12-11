package com.torxone.app.transport.tor

import android.content.Context
import android.net.ConnectivityManager
import java.net.Inet4Address
import java.net.Inet6Address

internal enum class TorIpMode { DUAL_STACK, IPV6_ONLY }

internal object TorNetworkProfile {
    fun selectMode(hasGlobalOrDefaultIpv4: Boolean, hasGlobalOrDefaultIpv6: Boolean): TorIpMode =
        if (hasGlobalOrDefaultIpv6 && !hasGlobalOrDefaultIpv4) TorIpMode.IPV6_ONLY else TorIpMode.DUAL_STACK

    fun detect(context: Context): TorIpMode = runCatching {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return TorIpMode.DUAL_STACK
        val network = connectivity.activeNetwork ?: return TorIpMode.DUAL_STACK
        val lp = connectivity.getLinkProperties(network) ?: return TorIpMode.DUAL_STACK
        val hasIpv4 = lp.linkAddresses.any { addr ->
            val ip = addr.address
            ip is Inet4Address && !ip.isLoopbackAddress && !ip.isLinkLocalAddress
        } || lp.routes.any { route ->
            route.isDefaultRoute && route.destination.address is Inet4Address
        }
        val hasIpv6 = lp.linkAddresses.any { addr ->
            val ip = addr.address
            ip is Inet6Address && !ip.isLoopbackAddress && !ip.isLinkLocalAddress
        } || lp.routes.any { route ->
            route.isDefaultRoute && route.destination.address is Inet6Address
        }
        selectMode(hasIpv4, hasIpv6)
    }.getOrDefault(TorIpMode.DUAL_STACK)

    fun torrcOptions(mode: TorIpMode): List<String> = when (mode) {
        TorIpMode.DUAL_STACK -> listOf(
            "CookieAuthentication 0",
            "ClientUseIPv6 1",
            "ClientUseIPv4 1",
            "ClientPreferIPv6ORPort auto"
        )
        TorIpMode.IPV6_ONLY -> listOf(
            "CookieAuthentication 0",
            "ClientUseIPv6 1",
            "ClientUseIPv4 0",
            "ClientPreferIPv6ORPort 1"
        )
    }
}
