package app.snaptok.security

import java.net.InetAddress
import java.net.Proxy
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request

// The approved addresses must be the addresses selected before connecting, even on rotating DNS.
internal fun shareClient(host: String, approved: List<InetAddress>) = OkHttpClient.Builder()
    .dns(object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (!host.equals(hostname, ignoreCase = true)) throw UnknownHostException()
            return approved
        }
    })
    .proxy(Proxy.NO_PROXY)
    .followRedirects(false)
    .followSslRedirects(false)
    .callTimeout(10, TimeUnit.SECONDS)
    .build()

internal fun fetchShareRedirect(url: URL, approved: List<InetAddress>): Pair<Int, String?> {
    val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0")
        .header("Accept-Encoding", "identity").header("Connection", "close").build()
    return shareClient(url.host, approved).newCall(request).execute().use { response ->
        response.code to response.headers.values("Location").singleOrNull()
    }
}
