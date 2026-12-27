package dev.remc.app.server

import java.net.Inet4Address
import java.net.NetworkInterface

object Net {
    /** Private IPv4 addresses of this phone (Wi-Fi / hotspot), e.g. 192.168.0.12. */
    fun lanAddresses(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
    }.getOrDefault(emptyList())
}
