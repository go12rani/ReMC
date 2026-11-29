package dev.remc.app.server

import java.io.File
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

    /** server-port from server.properties (written by the server on first start), default 25565. */
    fun serverPort(serverDir: File): Int =
        File(serverDir, "server.properties").takeIf { it.exists() }?.readLines()
            ?.firstOrNull { it.startsWith("server-port=") }?.substringAfter('=')?.trim()?.toIntOrNull() ?: 25565
}
