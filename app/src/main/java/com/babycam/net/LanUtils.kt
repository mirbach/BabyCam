package com.babycam.net

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket

/** Helpers that keep every connection on the local network. */
object LanUtils {
    private val ipv4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")
    private val ipv6Chars = Regex("^[0-9a-fA-F:.]+$")
    private val whitespace = Regex("""\s+""")
    private val mobileIfacePrefixes = listOf("rmnet", "v4-rmnet", "ccmni", "pdp", "tun", "ppp", "dummy", "clat")

    /** RFC1918 IPv4, IPv4/IPv6 link-local, IPv6 ULA (fc00::/7). */
    fun isPrivate(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isMulticastAddress) return false
        if (addr.isSiteLocalAddress || addr.isLinkLocalAddress) return true
        if (addr is Inet6Address) {
            val b0 = addr.address[0].toInt() and 0xff
            return (b0 and 0xfe) == 0xfc
        }
        return false
    }

    /**
     * True when [addr] is one of this phone's own addresses on a LAN interface (Wi-Fi, hotspot, Ethernet),
     * not on mobile data, a VPN tunnel or loopback. Used to refuse connections that arrive the wrong way.
     */
    fun isLanInterfaceAddress(addr: InetAddress): Boolean {
        val nif = runCatching { NetworkInterface.getByInetAddress(addr) }.getOrNull() ?: return false
        if (runCatching { nif.isLoopback || nif.isVirtual }.getOrDefault(true)) return false
        return mobileIfacePrefixes.none { nif.name.startsWith(it) }
    }

    /** Parses an IP literal without ever doing a DNS lookup. */
    fun parseLiteral(host: String): InetAddress? {
        val h = host.trim().removePrefix("[").removeSuffix("]").substringBefore('%')
        ipv4.matchEntire(h)?.let { m ->
            if (m.groupValues.drop(1).any { it.toInt() > 255 }) return null
            return runCatching { InetAddress.getByName(h) }.getOrNull()
        }
        if (h.contains(':') && ipv6Chars.matches(h)) {
            return runCatching { InetAddress.getByName(h) }.getOrNull()
        }
        return null
    }

    fun isPrivateLiteral(host: String): Boolean = parseLiteral(host)?.let(::isPrivate) ?: false

    /**
     * ICE candidate line: "candidate:FOUNDATION COMPONENT PROTO PRIORITY ADDRESS PORT typ TYPE ..."
     * Only candidates whose address is on the LAN are accepted.
     */
    fun isLanCandidate(candidate: String): Boolean {
        val parts = candidate.trim().split(whitespace)
        if (parts.size < 8) return false
        return isPrivateLiteral(parts[4])
    }

    /** Best guess for this phone's Wi-Fi (or hotspot / ethernet) IPv4 address. */
    fun lanIpv4(): String? {
        val ifaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull() ?: return null
        val candidates = ifaces
            .filter { runCatching { it.isUp && !it.isLoopback && !it.isVirtual }.getOrDefault(false) }
            .filter { nif -> mobileIfacePrefixes.none { nif.name.startsWith(it) } }
            .flatMap { nif ->
                nif.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .filter { it.isSiteLocalAddress }
                    .map { nif.name to it }
            }
        val preferred = candidates.firstOrNull { (name, _) ->
            name.startsWith("wlan") || name.startsWith("swlan") || name.startsWith("ap") || name.startsWith("eth")
        }
        return (preferred ?: candidates.firstOrNull())?.second?.hostAddress
    }

    /** Use the preferred port when free (so remembered addresses stay valid), else any free port. */
    fun pickPort(preferred: Int): Int {
        val free = runCatching {
            ServerSocket().use { s ->
                s.reuseAddress = true
                s.bind(InetSocketAddress(preferred))
            }
        }.isSuccess
        if (free) return preferred
        return ServerSocket(0).use { it.localPort }
    }
}
