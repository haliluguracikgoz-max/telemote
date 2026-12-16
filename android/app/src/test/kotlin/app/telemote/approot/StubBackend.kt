package app.telemote.approot

import app.telemote.backend.BackendClient
import app.telemote.backend.BackendConfiguration
import app.telemote.backend.BackendUser
import app.telemote.backend.InMemoryTokenStore
import app.telemote.backend.TokenStore
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest

/**
 * A local backend for the app's tests (the iOS `StubBackend`'s role), answering as docs/API.md says:
 * - `GET /v1/config` with an ETag, answering `304` to a request that sends the current one back;
 * - the email sign-in of [user] (any code), `GET /v1/me`, the refresh, sign-out and `DELETE /v1/me`;
 * - `POST /v1/events`, which accepts every event.
 * Anything else is a `404`.
 */
internal class StubBackend(initialConfig: String = config(), user: BackendUser = testUser()) : AutoCloseable {
    private val server = MockWebServer()
    private val recorded = CopyOnWriteArrayList<RecordedRequest>()
    private var isClosed = false

    /** The configuration document `GET /v1/config` returns; its ETag follows its content. */
    @Volatile
    var config: String = initialConfig

    /** The account the sign-in and `GET /v1/me` return. */
    @Volatile
    var user: BackendUser = user

    /** Every request so far, in order. */
    val requests: List<RecordedRequest> get() = recorded.toList()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recorded.add(request)
                return respond(request.method, request.url.encodedPath, request.headers["If-None-Match"])
            }
        }
        server.start()
    }

    /** A client of this backend, as the app builds it. */
    fun client(appVersion: String = "0.1.0", tokenStore: TokenStore = InMemoryTokenStore()): BackendClient =
        BackendClient(BackendConfiguration(baseUrl = server.url("/").toString(), appVersion = appVersion, build = "1"), tokenStore)

    /** How many requests went to [path] with [method]. */
    fun count(method: String, path: String): Int = requests.count { it.method == method && it.url.encodedPath == path }

    override fun close() {
        if (isClosed) return
        isClosed = true
        server.close()
    }

    private fun respond(method: String, path: String, etag: String?): MockResponse = when ("$method $path") {
        "GET /v1/config" -> configResponse(etag)
        "POST /v1/auth/email/start" -> json(202, """{"resendAfterSeconds":60,"expiresInSeconds":600,"codeLength":6}""")
        "POST /v1/auth/email/verify", "POST /v1/auth/refresh" -> json(200, session())
        "GET /v1/me" -> json(200, """{"user":${userJson()},"serverTime":"${Instant.now()}"}""")
        "POST /v1/auth/logout", "DELETE /v1/me" -> MockResponse.Builder().code(204).build()
        "POST /v1/events" -> json(200, """{"accepted":1,"rejected":0}""")
        else -> MockResponse.Builder().code(404).build()
    }

    private fun configResponse(etag: String?): MockResponse {
        val document = config
        val current = "\"" + Integer.toHexString(document.hashCode()) + "\""
        val response = MockResponse.Builder().addHeader("ETag", current)
        return if (etag == current) {
            response.code(304).build()
        } else {
            response.code(200).addHeader("Content-Type", "application/json").body(document).build()
        }
    }

    private fun session(): String =
        """{"accessToken":"stub-access","accessTokenExpiresIn":900,"refreshToken":"stub-refresh",""" +
            """"refreshTokenExpiresIn":7776000,"user":${userJson()},"isNewUser":false,"serverTime":"${Instant.now()}"}"""

    private fun userJson(): String {
        val user = user
        val dates = listOfNotNull(
            user.createdAt?.let { "\"createdAt\":\"$it\"" },
            user.firstLoginAt?.let { "\"firstLoginAt\":\"$it\"" },
            user.trialEndsAt?.let { "\"trialEndsAt\":\"$it\"" },
        )
        return (listOf("\"id\":\"${user.id}\"", "\"email\":\"${user.email}\"") + dates).joinToString(",", "{", "}")
    }

    private fun json(code: Int, body: String): MockResponse =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    companion object {
        /** A `GET /v1/config` document. */
        fun config(
            minimumAppVersion: String = "0.1.0",
            freeWindowHours: Int = 24,
            killSwitches: Set<String> = emptySet(),
        ): String = buildString {
            append("""{"minimumAppVersion":"$minimumAppVersion","freeWindowHours":$freeWindowHours,"killSwitches":{""")
            append(killSwitches.sorted().joinToString(",") { "\"$it\":true" })
            append("""},"features":{}}""")
        }
    }
}
