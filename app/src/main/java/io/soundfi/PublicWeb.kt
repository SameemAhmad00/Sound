package io.soundfi

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal object PublicWeb {
    private const val MAX_REDIRECTS = 3
    private val redirectCodes = setOf(301, 302, 303, 307, 308)
    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .protocols(listOf(Protocol.HTTP_1_1))
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val public = Dns.SYSTEM.lookup(hostname).filter(::isPublicAddress)
                if (public.isEmpty()) throw UnknownHostException("This address is outside the public internet.")
                return public
            }
        })
        .followRedirects(false)
        .callTimeout(10, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    fun <T> get(address: HttpUrl, accept: String, onResponse: (Response) -> T): T {
        var url = address
        for (redirect in 0..MAX_REDIRECTS) {
            check(url.username.isEmpty() && url.password.isEmpty()) { "Use a web address without login credentials." }
            check(url.port == if (url.isHttps) 443 else 80) { "Use the standard HTTP or HTTPS port." }
            val host = url.host
            if (host.contains(':') || host.all { it == '.' || it in '0'..'9' }) {
                check(isPublicAddress(InetAddress.getByName(host))) { "This address is outside the public internet." }
            } else {
                check(host.trimEnd('.').contains('.')) { "Enter a public web address." }
            }
            val request = Request.Builder()
                .url(url)
                .header("Accept", accept)
                .header("Cache-Control", "no-cache, no-store")
                .build()
            client.newCall(request).execute().use { response ->
                if (response.code !in redirectCodes) return onResponse(response)
                check(redirect < MAX_REDIRECTS) { "The page redirected too many times." }
                url = checkNotNull(response.header("Location")?.let(url::resolve)) {
                    "The website sent an invalid redirect."
                }
            }
        }
        error("The page redirected too many times.")
    }

    private fun isPublicAddress(address: InetAddress): Boolean {
        val bytes = address.address
        val first = bytes[0].toInt() and 255
        val second = bytes[1].toInt() and 255
        val third = bytes[2].toInt() and 255
        if (bytes.size == 4) {
            return when (first) {
                0, 10, 127, in 224..255 -> false
                100 -> second !in 64..127
                169 -> second != 254
                172 -> second !in 16..31
                192 -> second != 168 && !(second == 0 && (third == 0 || third == 2)) &&
                    !(second == 88 && third == 99)
                198 -> second !in 18..19 && !(second == 51 && third == 100)
                203 -> !(second == 0 && third == 113)
                else -> true
            }
        }
        val fourth = bytes[3].toInt() and 255
        // Allow IPv6 global unicast, excluding documentation, transition, and special allocations.
        return first in 0x20..0x3f &&
            !(first == 0x20 && second == 0x01 && (third <= 1 || (third == 0x0d && fourth == 0xb8))) &&
            !(first == 0x20 && second == 0x02) &&
            !(first == 0x3f && second == 0xff && third < 0x10)
    }
}
