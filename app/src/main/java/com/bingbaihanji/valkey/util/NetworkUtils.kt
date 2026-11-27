package com.bingbaihanji.valkey.util

import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkUtils {

    fun lanAddresses(): List<String> {
        return runCatching {
            NetworkInterface.getNetworkInterfaces()
                .asSequence()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { iface -> iface.inetAddresses.asSequence().map { iface to it } }
                .filter { (_, address) ->
                    address is Inet4Address && address.isSiteLocalAddress
                }
                .sortedBy { (iface, _) -> if (iface.name.startsWith("wlan")) 0 else 1 }
                .mapNotNull { (_, address) -> address.hostAddress }
                .distinct()
                .toList()
        }.getOrDefault(emptyList())
    }

    fun primaryAddress(): String = lanAddresses().firstOrNull() ?: "127.0.0.1"
}
