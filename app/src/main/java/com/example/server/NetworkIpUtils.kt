package com.example.server

import java.net.Inet4Address
import java.net.NetworkInterface

object NetworkIpUtils {

    /**
     * Finds the best LAN IPv4 address for local Wi-Fi or Mobile Hotspot clients (PC on same network).
     * Prioritizes Wi-Fi / hotspot / ethernet interfaces over cellular interfaces.
     */
    fun getLocalIpv4Address(): String {
        val candidates = mutableListOf<Pair<Int, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = nif.name.lowercase()
                val priority = when {
                    name.startsWith("wlan") || name.startsWith("wifi") -> 1
                    name.startsWith("ap") || name.startsWith("swlan") -> 2
                    name.startsWith("eth") || name.startsWith("rndis") || name.startsWith("usb") -> 3
                    name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("tun") -> 9
                    else -> 5
                }
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val ip = addr.hostAddress.orEmpty()
                        if (ip.isNotBlank() && !ip.startsWith("169.254.")) {
                            candidates.add(priority to ip)
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Fall back to loopback below
        }
        return candidates.minByOrNull { it.first }?.second ?: "127.0.0.1"
    }
}
