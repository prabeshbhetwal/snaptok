package app.snaptok.security

import app.snaptok.core.VideoLink
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class PublicNetworkGuardTest {
    @Test fun wellKnownNat64UsesTheSamePublicAddressRuleAsIpv4() {
        for (address in listOf("93.184.216.34", "8.8.8.8", "127.0.0.1", "10.1.2.3", "100.64.0.1", "192.0.2.1")) {
            assertEquals(address,
                PublicNetworkGuard.isPublicIpAddress(InetAddress.getByName(address)),
                PublicNetworkGuard.isPublicIpAddress(InetAddress.getByName("64:ff9b::$address")))
        }
    }

    @Test fun allowsGloballyRoutablePublicIpv4AndIpv6() {
        val allowed = listOf(
            byteArrayOf(1, 1, 1, 1),
            byteArrayOf(8, 8, 8, 8),
            byteArrayOf(93, 184.toByte(), 216.toByte(), 34),
            // 2606:4700:4700::1111
            byteArrayOf(0x26, 0x06, 0x47, 0x00, 0x47, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0x11, 0x11),
        )
        for (raw in allowed) {
            val addr = InetAddress.getByAddress(raw)
            assertTrue("Expected public IP: ${addr.hostAddress}", PublicNetworkGuard.isPublicIpAddress(addr))
        }
    }

    @Test fun blocksPrivateLoopbackLinkLocalCgnatMulticastAndWrappedIpv6() {
        val blocked = listOf(
            byteArrayOf(0, 0, 0, 1),
            byteArrayOf(10, 0, 0, 1),
            byteArrayOf(100, 64, 0, 1), // CGNAT 100.64.0.0/10
            byteArrayOf(100, 127, 255.toByte(), 254.toByte()),
            byteArrayOf(127, 0, 0, 1),
            byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()),
            byteArrayOf(172.toByte(), 16, 0, 1),
            byteArrayOf(192.toByte(), 168.toByte(), 1, 1),
            byteArrayOf(224.toByte(), 0, 0, 1),
            byteArrayOf(255.toByte(), 255.toByte(), 255.toByte(), 255.toByte()),
            // ::1
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
            // fc00::1 (ULA)
            byteArrayOf(0xfc.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
            // fe80::1 (link-local)
            byteArrayOf(0xfe.toByte(), 0x80.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
            // ::ffff:127.0.0.1 (IPv4-mapped IPv6)
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff.toByte(), 0xff.toByte(), 127, 0, 0, 1),
            // ::ffff:169.254.169.254
            byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xff.toByte(), 0xff.toByte(), 169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()),
            // 64:ff9b::10.0.0.1 (NAT64 private)
            byteArrayOf(0, 0x64, 0xff.toByte(), 0x9b.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 10, 0, 0, 1),
            // 2002:0a00:0001::1 (6to4 private 10.0.0.1)
            byteArrayOf(0x20, 0x02, 0x0a, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
            // 2001:db8::1 (documentation)
            byteArrayOf(0x20, 0x01, 0x0d, 0xb8.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1),
        )
        for (raw in blocked) {
            val addr = InetAddress.getByAddress(raw)
            assertFalse("Expected non-public IP to be blocked: ${addr.hostAddress}", PublicNetworkGuard.isPublicIpAddress(addr))
        }
    }

    @Test fun blocksWildcardDnsResolvingToPrivateIpAndDualStackMixedRecords() {
        val publicIp = InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val lan = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 1))

        assertEquals(listOf(publicIp), PublicNetworkGuard.requirePublicHost("media.example.org") { arrayOf(publicIp) })

        assertThrows(PublicNetworkBlockedException::class.java) {
            PublicNetworkGuard.requirePublicHost("127.0.0.1.nip.io") { arrayOf(loopback) }
        }
        assertThrows(PublicNetworkBlockedException::class.java) {
            PublicNetworkGuard.requirePublicHost("rebind.example.org") { arrayOf(publicIp, lan) }
        }
        assertThrows(PublicNetworkBlockedException::class.java) {
            PublicNetworkGuard.requirePublicUrl("http://media.example.org/video.mp4") { arrayOf(publicIp) }
        }
    }

    @Test fun detectsPunycodeAndRejectsSpoofedPlaylistDomains() {
        assertTrue(PublicNetworkGuard.isPunycodeUrl("https://xn--tktok-7va.example/video/123"))
        assertFalse(PublicNetworkGuard.isPunycodeUrl("https://www.tiktok.com/@creator/video/123"))
        assertFalse(VideoLink.isPlaylistUrl("https://evil-youtube.com/playlist?list=PL1234567890"))
        assertFalse(VideoLink.isPlaylistUrl("https://fake-soundcloud.com/artist/sets/mix"))
        assertFalse(VideoLink.isPlaylistUrl("https://not-vimeo.com/album/123"))
        assertTrue(VideoLink.isPlaylistUrl("https://www.youtube.com/playlist?list=PL1234567890"))
    }
}
