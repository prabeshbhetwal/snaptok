package app.snaptok.security

import app.snaptok.core.VideoLink
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale

class PublicNetworkBlockedException(message: String) : IOException(message)

/**
 * Enforces public-internet-only network egress across Kotlin HTTP clients and the native
 * Python runtime (defense against wildcard DNS SSRF, DNS rebinding, and private-IP redirects).
 */
object PublicNetworkGuard {
    private val punycodePrefix = "xn--"

    fun isPunycodeHost(host: String): Boolean =
        host.lowercase(Locale.ROOT).split('.').any { it.startsWith(punycodePrefix) }

    fun isPunycodeUrl(url: String): Boolean {
        val host = runCatching { URI(url).host }.getOrNull().orEmpty()
        return host.isNotEmpty() && isPunycodeHost(host)
    }

    /**
     * Returns true strictly when [address] belongs to globally routable public unicast space.
     * Rejects loopback, RFC 1918, CGNAT (100.64.0.0/10), link-local (169.254.0.0/16, fe80::/10),
     * ULA (fc00::/7), multicast, reserved/documentation ranges, and wrapped IPv4-in-IPv6 forms.
     */
    fun isPublicIpAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return false
        }
        return when (address) {
            is Inet4Address -> isPublicIpv4(address.address)
            is Inet6Address -> isPublicIpv6(address.address)
            else -> false
        }
    }

    /**
     * Resolves [host] and verifies every returned DNS record is globally routable public IP space.
     * Throws [PublicNetworkBlockedException] if the host is lexically unsafe or resolves to any
     * non-public IP address.
     */
    fun requirePublicHost(
        host: String,
        resolver: (String) -> Array<InetAddress> = InetAddress::getAllByName,
    ): List<InetAddress> {
        val normalized = host.lowercase(Locale.ROOT)
        if (!VideoLink.isSafePublicHost(normalized)) {
            throw PublicNetworkBlockedException("Local and private network addresses are blocked.")
        }
        val resolved = try {
            resolver(normalized).toList()
        } catch (error: Exception) {
            throw IOException("Could not resolve host '$normalized'.", error)
        }
        if (resolved.isEmpty() || resolved.any { !isPublicIpAddress(it) }) {
            throw PublicNetworkBlockedException("Blocked connection to a local or private network address.")
        }
        return resolved
    }

    fun requirePublicUrl(
        url: String,
        resolver: (String) -> Array<InetAddress> = InetAddress::getAllByName,
    ): List<InetAddress> {
        val uri = runCatching { URI(url) }.getOrNull()
            ?: throw PublicNetworkBlockedException("Invalid network URL.")
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        if (scheme != "https" || uri.userInfo != null || (uri.port != -1 && uri.port != 443) || host.isBlank()) {
            throw PublicNetworkBlockedException("Only public HTTPS destinations are permitted.")
        }
        return requirePublicHost(host, resolver)
    }

    private fun isPublicIpv4(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        return when {
            b0 == 0 -> false // 0.0.0.0/8 ("this network")
            b0 == 10 -> false // 10.0.0.0/8 (RFC 1918)
            b0 == 100 && b1 in 64..127 -> false // 100.64.0.0/10 (RFC 6598 CGNAT)
            b0 == 127 -> false // 127.0.0.0/8 (loopback)
            b0 == 169 && b1 == 254 -> false // 169.254.0.0/16 (link-local / cloud metadata)
            b0 == 172 && b1 in 16..31 -> false // 172.16.0.0/12 (RFC 1918)
            b0 == 192 && b1 == 0 && b2 == 0 -> false // 192.0.0.0/24 (IETF protocol)
            b0 == 192 && b1 == 0 && b2 == 2 -> false // 192.0.2.0/24 (TEST-NET-1)
            b0 == 192 && b1 == 88 && b2 == 99 -> false // 192.88.99.0/24 (6to4 relay)
            b0 == 192 && b1 == 168 -> false // 192.168.0.0/16 (RFC 1918)
            b0 == 198 && b1 in 18..19 -> false // 198.18.0.0/15 (benchmarking)
            b0 == 198 && b1 == 51 && b2 == 100 -> false // 198.51.100.0/24 (TEST-NET-2)
            b0 == 203 && b1 == 0 && b2 == 113 -> false // 203.0.113.0/24 (TEST-NET-3)
            b0 >= 224 -> false // 224.0.0.0/4 multicast + 240.0.0.0/4 reserved/broadcast
            else -> true
        }
    }

    private fun isPublicIpv6(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return false
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF

        // Unspecified (::) and loopback (::1)
        if ((0..14).all { bytes[it].toInt() == 0 } && (bytes[15].toInt() == 0 || bytes[15].toInt() == 1)) {
            return false
        }
        // IPv4-mapped IPv6 (::ffff:0:0/96) and IPv4-compatible (::/96)
        val firstTenZero = (0..9).all { bytes[it].toInt() == 0 }
        if (firstTenZero && (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF) {
            return isPublicIpv4(bytes.copyOfRange(12, 16))
        }
        if (firstTenZero && bytes[10].toInt() == 0 && bytes[11].toInt() == 0) {
            return isPublicIpv4(bytes.copyOfRange(12, 16))
        }
        // IPv4-translated (::ffff:0:0:0/96)
        if ((0..7).all { bytes[it].toInt() == 0 } &&
            (bytes[8].toInt() and 0xFF) == 0xFF && (bytes[9].toInt() and 0xFF) == 0xFF &&
            bytes[10].toInt() == 0 && bytes[11].toInt() == 0
        ) {
            return isPublicIpv4(bytes.copyOfRange(12, 16))
        }
        // NAT64 well-known prefix (64:ff9b::/96) and local-use (64:ff9b:1::/48)
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B) {
            if ((4..11).all { bytes[it].toInt() == 0 }) return isPublicIpv4(bytes.copyOfRange(12, 16))
            if (bytes[4].toInt() == 0 && (bytes[5].toInt() and 0xFF) == 1) return false
        }
        // Discard-only (100::/64)
        if (b0 == 0x01 && b1 == 0x00 && (2..7).all { bytes[it].toInt() == 0 }) return false
        // Teredo (2001::/32) and documentation (2001:db8::/32)
        if (b0 == 0x20 && b1 == 0x01 && ((b2 == 0x00 && b3 == 0x00) || (b2 == 0x0D && b3 == 0xB8))) return false
        // 6to4 (2002::/16): inspect embedded IPv4 address in bytes 2..5
        if (b0 == 0x20 && b1 == 0x02) return isPublicIpv4(bytes.copyOfRange(2, 6))
        // Unique Local Addresses (fc00::/7)
        if ((b0 and 0xFE) == 0xFC) return false
        // Link-local (fe80::/10) and deprecated site-local (fec0::/10)
        if (b0 == 0xFE && (b1 and 0xC0) in setOf(0x80, 0xC0)) return false
        // Multicast (ff00::/8)
        if (b0 == 0xFF) return false
        return true
    }

    /**
     * CPython 3.14 `sitecustomize.py` guard installed into the private Python runtime.
     * Enforces public-IP-only DNS resolution & socket connections whenever
     * `SNAPTOK_BLOCK_PRIVATE_NET=1` is set in the child process environment,
     * defeating wildcard DNS, DNS rebinding, and HTTP 30x redirects to private/local IPs.
     */
    const val PYTHON_GUARD_VERSION = "snaptok-ssrf-guard-v2"
    val PYTHON_SITECUSTOMIZE: String = """
# $PYTHON_GUARD_VERSION
import ipaddress
import os
import socket

if os.environ.get("SNAPTOK_BLOCK_PRIVATE_NET") == "1":
    _CGNAT = ipaddress.IPv4Network("100.64.0.0/10")
    _NAT64 = ipaddress.IPv6Network("64:ff9b::/96")
    _ORIG_GETADDRINFO = socket.getaddrinfo
    _ORIG_CONNECT = socket.socket.connect
    _ORIG_CONNECT_EX = socket.socket.connect_ex

    def _is_public_ip(host_str):
        try:
            clean = host_str.split("%", 1)[0]
            ip = ipaddress.ip_address(clean)
        except ValueError:
            return False
        if isinstance(ip, ipaddress.IPv6Address):
            # Python marks the well-known prefix reserved. Apply the IPv4 policy to its payload.
            if ip in _NAT64:
                return _is_public_ip(str(ipaddress.IPv4Address(ip.packed[-4:])))
            if ip.ipv4_mapped is not None:
                return _is_public_ip(str(ip.ipv4_mapped))
            if ip.sixtofour is not None:
                return _is_public_ip(str(ip.sixtofour))
            if ip.teredo is not None:
                return False
            return bool(ip.is_global) and not (
                ip.is_private or ip.is_loopback or ip.is_link_local or
                ip.is_multicast or ip.is_reserved or ip.is_unspecified or ip.is_site_local
            )
        if ip in _CGNAT or ip.packed[:3] in (bytes((192, 0, 0)), bytes((192, 88, 99))):
            return False
        return bool(ip.is_global) and not (
            ip.is_private or ip.is_loopback or ip.is_link_local or
            ip.is_multicast or ip.is_reserved or ip.is_unspecified
        )

    def _check_sockaddr(address):
        if isinstance(address, tuple) and address:
            host = address[0]
            if isinstance(host, str) and host and not _is_public_ip(host):
                raise PermissionError("SnapTok blocked a connection to a local or private network address.")

    def _guarded_getaddrinfo(host, port, family=0, type=0, proto=0, flags=0):
        results = _ORIG_GETADDRINFO(host, port, family, type, proto, flags)
        for entry in results:
            _check_sockaddr(entry[4])
        return results

    def _guarded_connect(self, address):
        if self.family in (socket.AF_INET, socket.AF_INET6):
            _check_sockaddr(address)
        return _ORIG_CONNECT(self, address)

    def _guarded_connect_ex(self, address):
        if self.family in (socket.AF_INET, socket.AF_INET6):
            _check_sockaddr(address)
        return _ORIG_CONNECT_EX(self, address)

    socket.getaddrinfo = _guarded_getaddrinfo
    socket.socket.connect = _guarded_connect
    socket.socket.connect_ex = _guarded_connect_ex
""".trimIndent() + "\n"
}
