package app.telemote.transport

import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import okhttp3.Dns
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

/** One OkHttp client whose dispatcher, threads and connection pool the transports share. */
internal object SharedOkHttp {
    val client: OkHttpClient by lazy { OkHttpClient.Builder().build() }
}

/**
 * How OkHttp reaches an endpoint. IP literals and host names go into the URL as they are. OkHttp's
 * URLs cannot carry an IPv6 zone id (`fe80::1%wlan0`), so such a literal is parsed here (no lookup)
 * and handed to OkHttp under a placeholder name that only this connection's resolver knows.
 */
internal class OkHttpRoute private constructor(val urlHost: String, val dns: Dns?) {
    companion object {
        private const val ZONED_HOST = "zoned-address.telemote.invalid"

        fun of(endpoint: UrlEndpoint): OkHttpRoute {
            if (!endpoint.host.contains('%')) return OkHttpRoute(endpoint.host, null)
            if (HostAddress.ipv6Bytes(endpoint.host) == null) throw TransportError.InvalidUrl
            val address = try {
                InetAddress.getByName(endpoint.host)
            } catch (_: UnknownHostException) {
                throw TransportError.ConnectionFailed // no such interface on this device
            }
            val dns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    if (hostname == ZONED_HOST) listOf(address) else throw UnknownHostException("unexpected host")
            }
            return OkHttpRoute(ZONED_HOST, dns)
        }
    }
}

/**
 * Requests as the transports hand them to OkHttp. OkHttp always gets an `http` URL: TLS, when the
 * original URL asks for it, happens in the socket below OkHttp ([LayeredSocket]). The Host header
 * stays the original URL's.
 */
internal object OkHttpRequests {
    /** The URL OkHttp requests: [host] and [port], with the path and query of [url] percent-encoded as given. */
    fun url(url: URI, host: String, port: Int): HttpUrl {
        val path = url.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        return try {
            HttpUrl.Builder()
                .scheme("http")
                .host(host)
                .port(port)
                .encodedPath(path)
                .encodedQuery(url.rawQuery)
                .build()
        } catch (_: IllegalArgumentException) {
            throw TransportError.InvalidUrl
        }
    }

    /**
     * [fields] (already checked by [HttpHeaderRules.validate]) as OkHttp headers, with the Host header
     * of [endpoint] unless [fields] name one.
     */
    fun headers(fields: Map<String, String>, endpoint: UrlEndpoint): Headers {
        val headers = Headers.Builder()
        for ((name, value) in fields) headers.addUnsafeNonAscii(name, value)
        if (headers["Host"] == null) headers["Host"] = hostHeader(endpoint)
        return headers.build()
    }

    /**
     * The Host header of the original URL: the port only when it is not the scheme's default, and an
     * IPv6 zone id never (it means nothing to the server).
     */
    fun hostHeader(endpoint: UrlEndpoint): String {
        val bare = endpoint.host.substringBefore('%')
        val host = if (bare.contains(':')) "[$bare]" else bare
        val defaultPort = if (endpoint.usesTls) 443 else 80
        return if (endpoint.port == defaultPort) host else "$host:${endpoint.port}"
    }
}
