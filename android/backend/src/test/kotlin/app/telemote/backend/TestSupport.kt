package app.telemote.backend

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient

/** Shared values and builders for the backend client tests (the iOS client's fixture). */
internal object Fixture {
    /** The client's clock in every test: `2027-01-15T08:00:00Z`. */
    val now: Instant = Instant.ofEpochSecond(1_800_000_000)

    /** `2026-12-13T10:00:00Z`: the account was created at its first sign-in. */
    val createdAt: Instant = Instant.ofEpochSecond(1_797_156_000)

    /** `2026-12-14T10:00:00Z`: the free window ends 24 hours later. */
    val trialEndsAt: Instant = createdAt.plusSeconds(86_400)

    /** `2027-01-15T08:00:05Z`: the server clock in fake responses runs 5 s ahead of [now]. */
    val serverTime: Instant = now.plusSeconds(5)

    /** What the client records from a fake response's `serverTime`. */
    val observation = ServerTimeObservation(serverTime, now)

    val user = BackendUser(
        id = "user-1",
        email = "user@example.com",
        createdAt = createdAt,
        firstLoginAt = createdAt,
        trialEndsAt = trialEndsAt,
    )

    /** [user] as the server sends it, with a field the client does not know. */
    const val USER_JSON = """{"id":"user-1","email":"user@example.com","createdAt":"2026-12-13T10:00:00Z",""" +
        """"firstLoginAt":"2026-12-13T10:00:00Z","trialEndsAt":"2026-12-14T10:00:00Z","plan":"ignored"}"""

    val clock: Clock = Clock.fixed(now, ZoneOffset.UTC)

    /** A stored session whose access token is still valid for ten minutes. */
    fun session(
        access: String = "access-1",
        refresh: String = "refresh-1",
        accessExpiresAt: Instant = now.plusSeconds(600),
        refreshExpiresAt: Instant = now.plusSeconds(86_400),
        user: BackendUser = Fixture.user,
        serverTime: ServerTimeObservation? = null,
    ) = StoredSession(access, refresh, accessExpiresAt, refreshExpiresAt, user, serverTime)

    fun response(status: Int, body: String = "", headers: Map<String, String> = emptyMap()): MockResponse {
        val builder = MockResponse.Builder().code(status).body(body)
        for ((name, value) in headers) {
            builder.addHeader(name, value)
        }
        return builder.build()
    }

    /** A `200` session response (`/verify`, `/refresh`). */
    fun sessionResponse(access: String, refresh: String, isNewUser: Boolean = false): MockResponse = response(
        200,
        """{"accessToken":"$access","accessTokenExpiresIn":900,"refreshToken":"$refresh",""" +
            """"refreshTokenExpiresIn":7776000,"user":$USER_JSON,"isNewUser":$isNewUser,""" +
            """"serverTime":"2027-01-15T08:00:05Z"}""",
        mapOf("Content-Type" to "application/json"),
    )

    /** A `200` `GET /v1/me` response. */
    fun meResponse(): MockResponse = response(200, """{"user":$USER_JSON,"serverTime":"2027-01-15T08:00:05Z"}""")

    /** An error response in the documented envelope. */
    fun errorResponse(
        status: Int,
        code: String,
        details: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): MockResponse {
        val detailsPart = details?.let { ""","details":$it""" }.orEmpty()
        return response(status, """{"error":{"code":"$code","message":"English text for logs"$detailsPart}}""", headers)
    }
}

/**
 * A fake backend: every request is recorded, then answered by [handler] on the server's thread
 * (which may block on a [Gate] to hold an answer in flight).
 */
internal class FakeServer(handler: (RecordedRequest) -> MockResponse) : AutoCloseable {
    private val server = MockWebServer()
    private val recorded = CopyOnWriteArrayList<RecordedRequest>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recorded.add(request)
                return handler(request)
            }
        }
        server.start()
    }

    val requests: List<RecordedRequest>
        get() = recorded.toList()

    /** The base URL with [path] (`/` by default). */
    fun url(path: String = "/"): String = server.url(path).toString()

    /** Requests a test saw, by path. */
    fun sentRequests(path: String): List<RecordedRequest> = requests.filter { it.url.encodedPath == path }

    /** A client of this server with the fixture's version, build and clock. */
    fun client(
        store: TokenStore = InMemoryTokenStore(),
        basePath: String = "/",
        requestTimeout: Duration = 15.seconds,
        httpClient: OkHttpClient = OkHttpClient(),
    ): BackendClient = BackendClient(
        BackendConfiguration(baseUrl = url(basePath), appVersion = "1.2.3", build = "45", requestTimeout = requestTimeout),
        store,
        Fixture.clock,
        Dispatchers.IO,
        httpClient,
    )

    override fun close() {
        server.close()
    }
}

/** The text of a recorded request's body. */
internal val RecordedRequest.text: String
    get() = body?.utf8().orEmpty()

/** Holds fake responses until the test opens it. */
internal class Gate {
    private val latch = CountDownLatch(1)

    /** Waits on the server's thread; gives up after ten seconds so a failing test still ends. */
    fun await() {
        latch.await(10, TimeUnit.SECONDS)
    }

    fun open() {
        latch.countDown()
    }
}

/** Runs a test that talks to a real local server, on real time, for at most 30 seconds. */
internal fun backendTest(block: suspend CoroutineScope.() -> Unit) {
    runBlocking {
        withTimeout(30.seconds) { block() }
    }
}

/** Polls [condition] until it holds or [timeout] passes; returns whether it held. */
internal suspend fun waitUntil(timeout: Duration = 5.seconds, condition: () -> Boolean): Boolean {
    val deadline = System.nanoTime() + timeout.inWholeNanoseconds
    while (!condition()) {
        if (System.nanoTime() > deadline) return false
        delay(2.milliseconds)
    }
    return true
}

/** The [BackendError] [block] fails with; fails the test when it returns. */
internal suspend fun backendError(block: suspend () -> Unit): BackendError {
    try {
        block()
    } catch (error: BackendException) {
        return error.error
    }
    throw AssertionError("Expected a BackendException")
}
