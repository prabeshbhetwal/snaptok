package app.snaptok.security

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.UnknownHostException
import javax.net.SocketFactory
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class ShareRedirectTest {
    private val host = "www.instagram.com"
    private val address = InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))

    @Test fun onlyApprovedAddressesReachSocketConnect() {
        val attempts = mutableListOf<SocketAddress>()
        val client = shareClient(host, listOf(address)).newBuilder().socketFactory(object : SocketFactory() {
            override fun createSocket() = object : Socket() {
                override fun connect(endpoint: SocketAddress, timeout: Int) {
                    attempts += endpoint
                    throw IOException("Recorded attempt")
                }
            }
            override fun createSocket(host: String?, port: Int): Socket = error("unexpected host lookup")
            override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket = error("unused")
            override fun createSocket(address: InetAddress?, port: Int): Socket = error("unused")
            override fun createSocket(address: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket = error("unused")
        }).build()
        val request = Request.Builder().url("https://$host/share/p/BAtoken/").build()
        assertThrows(IOException::class.java) { client.newCall(request).execute().close() }
        assertEquals(listOf(InetSocketAddress(address, 443)), attempts)
        assertThrows(UnknownHostException::class.java) { client.dns.lookup("example.org") }
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
    }
}
