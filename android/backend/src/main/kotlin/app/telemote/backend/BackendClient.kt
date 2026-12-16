package app.telemote.backend

import java.time.Clock
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import okhttp3.OkHttpClient

/**
 * The Telemote backend (docs/API.md) over OkHttp, always with the system's trust store.
 *
 * - Sign-in: [startEmailSignIn] emails a code; [verifyEmailCode] trades it for a session.
 * - The session (both tokens and the user) is kept by a [TokenStore] ([EncryptedTokenStore] in the
 *   app) and cached in memory. [storedUser] reads the store without network access, for a fast
 *   cold start.
 * - Authenticated calls refresh the access token first when it is (nearly) expired, and once more
 *   when the server answers 401. Concurrent calls share one refresh, and the rotated refresh token
 *   is stored before the new access token is used.
 * - When the server rejects the refresh token, the session is cleared and [sessionChanges] reports
 *   [SessionChange.SignedOut] with [SignOutReason.SessionExpired]. Offline and server errors keep
 *   the session.
 * - Every response that carries the user (verify, refresh, `GET /v1/me`) updates the stored user,
 *   free window included, and the server clock observation, and is reported as
 *   [SessionChange.Synced].
 * - Emails, codes and tokens are never logged and never persisted outside the token store.
 *
 * Calls fail with a [BackendException] carrying the [BackendError]; a cancelled coroutine gets its
 * `CancellationException`.
 */
class BackendClient internal constructor(
    val configuration: BackendConfiguration,
    private val tokenStore: TokenStore,
    private val clock: Clock,
    dispatcher: CoroutineDispatcher,
    httpClient: OkHttpClient,
) {
    /**
     * @param configuration where the backend is and which build calls it.
     * @param tokenStore keeps the session ([EncryptedTokenStore.create] in the app).
     * @param clock the device clock, for token expiry and server clock observations.
     * @param dispatcher runs the shared token refresh, which outlives the call that started it.
     */
    constructor(
        configuration: BackendConfiguration,
        tokenStore: TokenStore,
        clock: Clock = Clock.systemUTC(),
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(configuration, tokenStore, clock, dispatcher, BackendHttp.defaultClient())

    private val http = BackendHttp(httpClient, configuration)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** Guards the state below. It is never held while a request is on the network. */
    private val mutex = Mutex()

    /** The session in memory, loaded lazily from [tokenStore]. */
    private var session: StoredSession? = null
    private var hasLoadedSession = false

    /**
     * Bumped whenever a session starts or ends, so a refresh that finishes after a sign-out (or a
     * new sign-in) is dropped instead of reviving the old session.
     */
    private var sessionGeneration = 0

    /** The one refresh in flight; concurrent callers await it. */
    private var refreshTask: CompletableDeferred<StoredSession>? = null

    private val changes = MutableSharedFlow<SessionChange>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Session starts and ends as they happen, to every collector from the moment it collects. */
    val sessionChanges: SharedFlow<SessionChange> = changes.asSharedFlow()

    // Sign-in

    /**
     * Emails a sign-in code (`POST /v1/auth/email/start`). [locale] picks the email's language
     * (`en|fr|es|tr|ar`; regional tags such as `tr-TR` work; anything else gets English).
     */
    suspend fun startEmailSignIn(email: String, locale: String?): EmailCodeDelivery {
        val response = http.send(HttpMethod.Post, "/v1/auth/email/start", body = Wire.emailStartRequest(email.trim(), locale))
        if (!response.isSuccess) throw BackendException(BackendHttp.error(response))
        return Wire.emailCodeDelivery(response.body)
    }

    /**
     * Trades the emailed code for a session (`POST /v1/auth/email/verify`). The session is stored,
     * and [SessionChange.SignedIn] reported, before this returns.
     */
    suspend fun verifyEmailCode(email: String, code: String): SignInResult {
        val body = Wire.verifyRequest(email.trim(), code, configuration)
        val response = http.send(HttpMethod.Post, "/v1/auth/email/verify", body = body)
        if (!response.isSuccess) throw BackendException(BackendHttp.error(response))
        val wire = Wire.sessionResponse(response.body)
        val newSession = wire.toStoredSession(clock.instant())
        mutex.withLock { beginLocked(newSession) }
        return SignInResult(newSession.user, wire.isNewUser ?: false)
    }

    // Session

    /**
     * The stored session's user, read from the token store without network access, so the app can
     * open signed in at launch. Null when there is no session or its refresh token has expired.
     */
    suspend fun storedUser(): BackendUser? {
        val stored = attempt { tokenStore.load() } ?: return null
        return stored.user.takeIf { stored.refreshTokenExpiresAt.isAfter(clock.instant()) }
    }

    /**
     * The server clock as the last response for the stored session reported it, read like
     * [storedUser] (for the free window at launch, offline). Null when there is no session or no
     * observation yet.
     */
    suspend fun storedServerTime(): ServerTimeObservation? = attempt { tokenStore.load() }?.serverTime

    /**
     * Refreshes the session now and returns its user (at launch, in the background). When the
     * server rejects the session it is cleared and [BackendError.SessionExpired] is thrown.
     */
    suspend fun refreshSession(): BackendUser {
        val current = mutex.withLock { loadedSessionLocked() }
        return refreshed(replacing = current.accessToken).user
    }

    /**
     * The signed-in user as the server knows it (`GET /v1/me`); also updates the stored user and the
     * server clock observation ([SessionChange.Synced]).
     */
    suspend fun currentUser(): BackendUser {
        val generation = mutex.withLock { sessionGeneration }
        val response = sendAuthorized(HttpMethod.Get, "/v1/me")
        if (!response.isSuccess) throw BackendException(BackendHttp.error(response))
        val wire = Wire.meResponse(response.body)
        val observation = wire.serverTime?.let { ServerTimeObservation(it, clock.instant()) }
        mutex.withLock {
            // A sign-out or another sign-in while the request was in flight makes it stale.
            if (generation == sessionGeneration) recordSyncLocked(wire.user, observation)
        }
        return wire.user
    }

    /**
     * Signs out. The local session is cleared first ([SignOutReason.UserInitiated]), then the server
     * session is revoked when the server is reachable; failures there are ignored.
     */
    suspend fun signOut() {
        val ended = mutex.withLock {
            val current = attempt { loadedSessionLocked() }
            // Not signed in: nothing to end. A store that cannot be read now is cleared all the same.
            if (current == null && hasLoadedSession) return
            endLocked(SignOutReason.UserInitiated, reportAlways = true)
            current
        }
        ended?.let { revokeOnServer(it) }
    }

    /**
     * Deletes the account and all its server data (`DELETE /v1/me`), then clears the local session
     * ([SignOutReason.AccountDeleted]). When this throws, the session is kept (except for
     * [BackendError.SessionExpired]).
     */
    suspend fun deleteAccount() {
        val response = sendAuthorized(HttpMethod.Delete, "/v1/me")
        if (!response.isSuccess) throw BackendException(BackendHttp.error(response))
        mutex.withLock { endLocked(SignOutReason.AccountDeleted) }
    }

    // Remote config

    /**
     * The remote configuration (`GET /v1/config`, unauthenticated). Pass the last snapshot to
     * revalidate it by its ETag: when it is unchanged (`304`), [previous] is returned.
     */
    suspend fun remoteConfig(previous: RemoteConfigSnapshot? = null): RemoteConfigSnapshot {
        val headers = previous?.etag?.let { mapOf("If-None-Match" to it) }.orEmpty()
        val query = listOf("platform" to configuration.platform, "appVersion" to configuration.appVersion)
        val response = http.send(HttpMethod.Get, "/v1/config", query = query, headers = headers)
        if (response.status == 304 && previous != null) return previous
        if (response.status != 200) throw BackendException(BackendHttp.error(response))
        val document = Wire.parseOrNull(response.body) as? JsonObject
            ?: throw BackendException(BackendError.InvalidResponse)
        return RemoteConfigSnapshot(RemoteConfig.from(document), response.header("ETag"))
    }

    // Analytics and diagnostics (ADR 0004). The app calls these only while the user shares usage
    // and diagnostics. Neither the events, the payloads nor the answers are logged.

    /** The `client` object for this build: platform, version and build from the configuration, and what only the app knows. */
    fun telemetryClient(osVersion: String?, environment: TelemetryClient.Environment?, locale: String?): TelemetryClient =
        TelemetryClient(
            platform = configuration.platform,
            appVersion = configuration.appVersion,
            build = configuration.build,
            osVersion = osVersion,
            environment = environment,
            locale = locale,
        )

    /**
     * Sends usage events (`POST /v1/events`), at most [MAXIMUM_EVENTS_PER_BATCH].
     *
     * Returns what the server did with the batch, which is done either way: a `400` (a malformed
     * batch) comes back as every event rejected. An empty list sends nothing.
     *
     * Fails with:
     * - [BackendError.PayloadTooLarge] (more than [MAXIMUM_EVENTS_PER_BATCH] events or over 256 KiB,
     *   then nothing is sent; or a `413`) and [BackendError.InvalidResponse] (a `202` whose counts
     *   cannot be read): the batch is done, drop it.
     * - [BackendError.RateLimited], [BackendError.Server] (5xx), [BackendError.Offline] and
     *   [BackendError.Cancelled] ([BackendError.isRetryable]): keep the batch and retry later, after
     *   `retryAfterSeconds` for a rate limit.
     * - [BackendError.NotSignedIn] and [BackendError.SessionExpired]: there is no session to send
     *   with. A `401` first refreshes the session and retries once.
     */
    suspend fun sendEvents(client: TelemetryClient, events: List<AnalyticsEvent>): EventBatchResult {
        if (events.isEmpty()) return EventBatchResult(accepted = 0, rejected = 0)
        if (events.size > MAXIMUM_EVENTS_PER_BATCH) throw BackendException(BackendError.PayloadTooLarge)
        val document = buildJsonObject {
            put("client", client.toJson(includesLocale = true))
            put("events", JsonArray(events.map { it.toJson() }))
        }
        val body = Wire.json.encodeToString(JsonObject.serializer(), document).encodeToByteArray()
        if (body.size > MAXIMUM_EVENTS_BODY_BYTES) throw BackendException(BackendError.PayloadTooLarge)
        val response = sendAuthorized(HttpMethod.Post, "/v1/events", body)
        if (response.status == 400) return EventBatchResult(accepted = 0, rejected = events.size)
        if (!response.isSuccess) throw BackendException(BackendHttp.error(response))
        return Wire.eventBatchResult(response.body)
    }

    /**
     * Sends one diagnostics payload (`POST /v1/diagnostics`) as it is, after the app removed
     * anything personal from it. The app's language is not sent with it.
     *
     * Returns [DiagnosticDelivery.Stored], or [DiagnosticDelivery.Refused] for a `400` or for a
     * payload that is not a JSON object with at least one member (then nothing is sent). The payload
     * is done either way. Fails as [sendEvents] does, with [BackendError.PayloadTooLarge] over 1 MiB
     * (then nothing is sent).
     */
    suspend fun sendDiagnostics(client: TelemetryClient, kind: DiagnosticKind, payload: ByteArray): DiagnosticDelivery {
        val clientJson = Wire.json.encodeToString(JsonObject.serializer(), client.toJson(includesLocale = false))
        val body = """{"client":$clientJson,"kind":"${kind.wireName}","payload":""".encodeToByteArray() + payload +
            "}".encodeToByteArray()
        if (body.size > MAXIMUM_DIAGNOSTIC_BODY_BYTES) throw BackendException(BackendError.PayloadTooLarge)
        if (!isNonEmptyJsonObject(payload)) return DiagnosticDelivery.Refused
        val response = sendAuthorized(HttpMethod.Post, "/v1/diagnostics", body)
        if (response.status == 400) return DiagnosticDelivery.Refused
        if (!response.isSuccess) throw BackendException(BackendHttp.error(response))
        return DiagnosticDelivery.Stored
    }

    companion object {
        /** The most events one [sendEvents] call may carry; the server refuses longer batches. */
        const val MAXIMUM_EVENTS_PER_BATCH = 100

        /** An access token closer than this to its expiry is refreshed before it is used. */
        internal val expiryLeeway = 30.seconds

        /** Larger request bodies are refused with `413` (docs/API.md), so they are not sent. */
        internal const val MAXIMUM_EVENTS_BODY_BYTES = 256 * 1024
        internal const val MAXIMUM_DIAGNOSTIC_BODY_BYTES = 1024 * 1024

        private val revokeTimeout = 10.seconds

        /** True when [data] is a JSON object with at least one member. */
        internal fun isNonEmptyJsonObject(data: ByteArray): Boolean =
            (Wire.parseOrNull(data) as? JsonObject)?.isNotEmpty() == true
    }

    // Session state. The functions named `...Locked` run with `mutex` held.

    private suspend fun loadedSessionLocked(): StoredSession {
        if (!hasLoadedSession) {
            session = try {
                tokenStore.load()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // The store cannot be read now (the Keystore is unavailable): try again later.
                throw BackendException(BackendError.NotSignedIn, error)
            }
            hasLoadedSession = true
        }
        return session ?: throw BackendException(BackendError.NotSignedIn)
    }

    private suspend fun beginLocked(newSession: StoredSession) {
        sessionGeneration += 1
        // A refresh of the old session still in flight ends for its own callers only.
        refreshTask = null
        session = newSession
        hasLoadedSession = true
        store(newSession)
        changes.tryEmit(SessionChange.SignedIn(newSession.user))
        newSession.serverTime?.let { changes.tryEmit(SessionChange.Synced(newSession.user, it)) }
    }

    /** Ends the session and reports [reason] when there was one, or always with [reportAlways]. */
    private suspend fun endLocked(reason: SignOutReason, reportAlways: Boolean = false) {
        val hadSession = reportAlways || attempt { loadedSessionLocked() } != null
        sessionGeneration += 1
        refreshTask = null
        session = null
        hasLoadedSession = true
        withContext(NonCancellable) { attempt { tokenStore.clear() } }
        if (hadSession) {
            changes.tryEmit(SessionChange.SignedOut(reason))
        }
    }

    /** Stores what a `GET /v1/me` response says about the current session and reports it. */
    private suspend fun recordSyncLocked(user: BackendUser, serverTime: ServerTimeObservation?) {
        val current = session ?: return
        if (current.user.id != user.id) return
        val updated = current.copy(user = user, serverTime = serverTime ?: current.serverTime)
        if (updated != current) {
            session = updated
            store(updated)
        }
        serverTime?.let { changes.tryEmit(SessionChange.Synced(user, it)) }
    }

    private suspend fun store(session: StoredSession) {
        withContext(NonCancellable) { attempt { tokenStore.save(session) } }
    }

    // Refresh

    /** A session whose access token is not about to expire, refreshed first when needed. */
    private suspend fun usableSession(): StoredSession {
        val current = mutex.withLock { loadedSessionLocked() }
        val remaining = java.time.Duration.between(clock.instant(), current.accessTokenExpiresAt)
        if (remaining.toMillis() > expiryLeeway.inWholeMilliseconds) return current
        return refreshed(replacing = current.accessToken)
    }

    /**
     * The session after a refresh that replaces [replacing], the stale access token. Concurrent
     * callers share one refresh; a caller whose token was already replaced gets the current session
     * at once. The refresh runs in the client's scope, so it finishes even when its first caller is
     * cancelled.
     */
    private suspend fun refreshed(replacing: String): StoredSession {
        val task = mutex.withLock {
            val current = loadedSessionLocked()
            if (current.accessToken != replacing) return current
            refreshTask ?: CompletableDeferred<StoredSession>().also { task ->
                refreshTask = task
                val generation = sessionGeneration
                scope.launch { runRefresh(task, current, generation) }
            }
        }
        return task.await()
    }

    /** Runs the shared refresh [task] to its end, whatever happens to the callers awaiting it. */
    private suspend fun runRefresh(task: CompletableDeferred<StoredSession>, stale: StoredSession, generation: Int) {
        val refreshed = try {
            val response = http.send(HttpMethod.Post, "/v1/auth/refresh", body = Wire.refreshRequest(stale.refreshToken))
            withContext(NonCancellable) { mutex.withLock { finishRefreshLocked(task, stale, generation, response) } }
        } catch (error: Throwable) {
            withContext(NonCancellable) { mutex.withLock { if (refreshTask === task) refreshTask = null } }
            task.completeExceptionally(error)
            return
        }
        task.complete(refreshed)
    }

    /**
     * Applies a refresh answer. [task] stops being the shared refresh in the same step, so a caller
     * whose new access token is refused later starts a refresh of its own.
     */
    private suspend fun finishRefreshLocked(
        task: CompletableDeferred<StoredSession>,
        stale: StoredSession,
        generation: Int,
        response: HttpResult,
    ): StoredSession {
        if (refreshTask === task) refreshTask = null
        // Signed out, or signed in again, while the refresh was in flight: its result is stale.
        if (generation != sessionGeneration) return loadedSessionLocked()
        if (!response.isSuccess) {
            if (response.status != 401) throw BackendException(BackendHttp.error(response))
            endLocked(SignOutReason.SessionExpired)
            throw BackendException(BackendError.SessionExpired)
        }
        val fresh = Wire.sessionResponse(response.body).toStoredSession(clock.instant())
        val next = fresh.copy(serverTime = fresh.serverTime ?: stale.serverTime)
        // Persist the rotated refresh token before the new access token is used (docs/API.md).
        store(next)
        session = next
        val serverTime = next.serverTime
        if (serverTime != null && serverTime != stale.serverTime) {
            changes.tryEmit(SessionChange.Synced(next.user, serverTime))
        }
        return next
    }

    /**
     * Revokes an ended session on the server: logout with its access token; when that token has
     * expired, one refresh with its refresh token (never stored) to log out with the new one.
     */
    private suspend fun revokeOnServer(ended: StoredSession) {
        val first = attempt {
            http.send(HttpMethod.Post, "/v1/auth/logout", accessToken = ended.accessToken, timeout = revokeTimeout)
        } ?: return
        if (first.status != 401) return
        val refresh = attempt {
            http.send(HttpMethod.Post, "/v1/auth/refresh", body = Wire.refreshRequest(ended.refreshToken), timeout = revokeTimeout)
        } ?: return
        if (!refresh.isSuccess) return
        val wire = attempt { Wire.sessionResponse(refresh.body) } ?: return
        attempt { http.send(HttpMethod.Post, "/v1/auth/logout", accessToken = wire.accessToken, timeout = revokeTimeout) }
    }

    // Requests

    /**
     * Sends with the access token; on 401 refreshes once and retries. A second 401 means the server
     * ended the session: it is cleared and [BackendError.SessionExpired] is thrown.
     */
    internal suspend fun sendAuthorized(method: HttpMethod, path: String, body: ByteArray? = null): HttpResult {
        val current = usableSession()
        val first = http.send(method, path, body = body, accessToken = current.accessToken)
        if (first.status != 401) return first
        val renewed = refreshed(replacing = current.accessToken)
        val second = http.send(method, path, body = body, accessToken = renewed.accessToken)
        if (second.status != 401) return second
        mutex.withLock {
            if (session?.accessToken == renewed.accessToken) endLocked(SignOutReason.SessionExpired)
        }
        throw BackendException(BackendError.SessionExpired)
    }
}

/** [block]'s value, or null when it fails; a cancellation still cancels. */
private inline fun <T> attempt(block: () -> T): T? =
    try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        null
    }
