// Ported from ios/Packages/Transport/Sources/Transport/Apple/URLSessionHTTPClient.swift.
package app.telemote.transport

import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/**
 * [HttpClient] on OkHttp: no cookies, cache, proxy or stored credentials; redirects are returned
 * instead of followed; [HttpRequest.timeout] bounds the whole exchange; reading stops at
 * [HttpRequest.maximumResponseBytes]; TLS follows the [ServerTrust] rules (trust on first use only for
 * private IP literals). Network work runs on [dispatcher].
 *
 * Plain HTTP connections stay open for the next request (docs/protocols/roku.md: one warm keep-alive
 * connection keeps a key press within the latency budget). When a kept connection turns out to be
 * closed, OkHttp sends the request once more on a new connection: a TV that closed the connection
 * never saw the request. TLS connections are never kept, so every request checks the certificate
 * against its own [ServerTrust].
 */
class OkHttpHttpClient(
    private val sockets: SocketBinding = SocketBinding.SYSTEM,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : HttpClient {
    private val plainSockets = BindingSocketFactory(sockets)
    private val base: OkHttpClient = SharedOkHttp.client.newBuilder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectionPool(ConnectionPool(MAX_IDLE_CONNECTIONS, KEEP_ALIVE.inWholeSeconds, TimeUnit.SECONDS))
        .build()

    override suspend fun send(request: HttpRequest): HttpResponse = withContext(dispatcher) {
        val endpoint = UrlEndpoint.http(request.url)
        HttpHeaderRules.validate(request.headers)
        val record = TlsHandshakeRecord()
        val tls = if (endpoint.usesTls) {
            request.trust.preflight(endpoint.host)
            TlsClientSetup(request.trust, endpoint.host, endpoint.port, keyManager = null, record = record)
        } else {
            null
        }
        val route = OkHttpRoute.of(endpoint)
        val okRequest = Request.Builder()
            .url(OkHttpRequests.url(request.url, route.urlHost, endpoint.port))
            .headers(OkHttpRequests.headers(request.headers, endpoint))
            .method(request.method.verb, body(request))
            .build()
        val timeoutMillis = request.timeout.inWholeMilliseconds.coerceIn(1, Int.MAX_VALUE.toLong())
        val call = client(tls, route, timeoutMillis).newCall(okRequest)
        // OkHttp's call timeout bounds the exchange too; this one also covers a call stuck where
        // OkHttp cannot interrupt it, such as a host name lookup.
        withTimeoutOrNull(request.timeout) {
            call.executeOn(record) { response -> read(response, request.maximumResponseBytes) }
        } ?: throw TransportError.TimedOut
    }

    /** A client for one request: its timeouts, and a kept connection only for plain HTTP. */
    private fun client(tls: TlsClientSetup?, route: OkHttpRoute, timeoutMillis: Long): OkHttpClient {
        val builder = base.newBuilder()
            .callTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
            .connectTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        if (tls == null && route.dns == null) return builder.socketFactory(plainSockets).build()
        // A TLS connection answers to this request's trust, a zoned address to its own resolver:
        // neither may serve another request.
        route.dns?.let(builder::dns)
        val socketFactory = when (tls) {
            null -> plainSockets
            else -> LayeredSocketFactory(sockets, tls, timeoutMillis.toInt()) { input -> input }
        }
        return builder
            .socketFactory(socketFactory)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.MILLISECONDS))
            .retryOnConnectionFailure(false)
            .build()
    }

    /**
     * Runs this call on [dispatcher] and reads its response there with [read]. Cancelling the caller
     * (or its timeout) cancels the call: OkHttp closes the socket, a blocked read ends at once, and
     * the caller does not wait for it. Failures arrive as [TransportError]s.
     */
    private suspend fun <T> Call.executeOn(record: TlsHandshakeRecord, read: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            dispatcher.asExecutor().execute {
                val result = try {
                    Result.success(this@executeOn.execute().use(read))
                } catch (error: TransportError) {
                    Result.failure(error)
                } catch (error: IOException) {
                    Result.failure(TransportErrors.from(error, record))
                } catch (_: IllegalArgumentException) {
                    Result.failure(TransportError.ConnectionFailed) // a response OkHttp could not take apart
                } catch (_: IllegalStateException) {
                    Result.failure(TransportError.ConnectionFailed)
                }
                continuation.resumeWith(result)
            }
        }

    private companion object {
        /** Kept connections: a few TVs, each with a key connection and a query connection. */
        const val MAX_IDLE_CONNECTIONS = 4

        /** How long an idle connection stays open: a viewing session's pauses between presses. */
        val KEEP_ALIVE = 1.minutes

        const val READ_BUFFER = 8_192

        /**
         * The request body. POST and PUT always carry one (OkHttp requires it; an empty one is sent
         * as `Content-Length: 0`); a GET with a body cannot be sent ([TransportError.InvalidUrl]).
         */
        fun body(request: HttpRequest): RequestBody? {
            val bytes = request.body?.takeUnless { it.isEmpty() }?.toByteArray()
            return when (request.method) {
                HttpRequest.Method.Get -> if (bytes == null) null else throw TransportError.InvalidUrl
                HttpRequest.Method.Delete -> bytes?.toRequestBody()
                HttpRequest.Method.Post, HttpRequest.Method.Put -> (bytes ?: ByteArray(0)).toRequestBody()
            }
        }

        /** The status, headers and body of [response], failing once the body passes [limit] bytes. */
        fun read(response: Response, limit: Int): HttpResponse {
            val body = ResponseBodyAccumulator(limit)
            body.checkDeclaredLength(response.body.contentLength())
            val input = response.body.byteStream()
            val buffer = ByteArray(READ_BUFFER)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                body.append(buffer, 0, count)
            }
            return HttpResponse(response.code, headers(response.headers), body.body)
        }

        /** Header names lower-cased; the values of a repeated header joined with ", ", as on iOS. */
        fun headers(headers: Headers): Map<String, String> =
            HttpHeaderRules.normalized(headers.toMultimap().mapValues { (_, values) -> values.joinToString(", ") })
    }
}
