// Ported from ios/Packages/Transport/Sources/TransportTesting/FakeConveniences.swift.
package app.telemote.transport.testing

import app.telemote.core.Bytes
import app.telemote.core.encodeUtf8
import app.telemote.transport.HttpRequest
import app.telemote.transport.HttpResponse

/** One answer of `FakeHttpClient(routes)`: a method and a path. */
class HttpRoute(
    val method: HttpRequest.Method,
    /**
     * The percent-encoded path, such as `/query/device-info` or `/keypress/Lit_%20`, or `*` for every
     * path. The query is not compared.
     */
    val path: String,
    val respond: suspend (HttpRequest) -> HttpResponse,
) {
    /** A fixed answer. */
    constructor(
        method: HttpRequest.Method,
        path: String,
        status: Int = 200,
        headers: Map<String, String> = emptyMap(),
        body: Bytes = Bytes.EMPTY,
    ) : this(method, path, fixed(HttpResponse(status, headers, body)))

    /** A fixed UTF-8 text answer. */
    constructor(
        method: HttpRequest.Method,
        path: String,
        status: Int = 200,
        headers: Map<String, String> = emptyMap(),
        text: String,
    ) : this(method, path, status, headers, text.encodeUtf8())

    fun matches(request: HttpRequest): Boolean =
        request.method == method && (path == "*" || request.url.rawPath == path)

    private companion object {
        fun fixed(response: HttpResponse): suspend (HttpRequest) -> HttpResponse = { response }
    }
}
