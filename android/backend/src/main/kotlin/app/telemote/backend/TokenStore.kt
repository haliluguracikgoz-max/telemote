package app.telemote.backend

import java.time.Instant
import java.time.format.DateTimeParseException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * The signed-in session as a [TokenStore] keeps it: both tokens, their expiry times, the user, and
 * the server clock as the last response reported it (so the free window works offline at launch).
 * Tokens are secrets, so [toString] never contains them.
 *
 * @property serverTime null until a response with `serverTime` arrived.
 */
data class StoredSession(
    val accessToken: String,
    val refreshToken: String,
    val accessTokenExpiresAt: Instant,
    val refreshTokenExpiresAt: Instant,
    val user: BackendUser,
    val serverTime: ServerTimeObservation? = null,
) {
    override fun toString(): String = "StoredSession(user=${user.id}, tokens=<redacted>)"
}

/**
 * Keeps the session. The app uses [EncryptedTokenStore]; nothing else may persist emails, codes or
 * tokens. Implementations must be safe to call from any coroutine.
 */
interface TokenStore {
    /** The stored session, or null when there is none. */
    suspend fun load(): StoredSession?

    /** Replaces the stored session. */
    suspend fun save(session: StoredSession)

    /** Removes the stored session (no error when there is none). */
    suspend fun clear()
}

/** A token store in memory, for tests and previews. */
class InMemoryTokenStore(session: StoredSession? = null) : TokenStore {
    private val mutex = Mutex()
    private var stored: StoredSession? = session

    override suspend fun load(): StoredSession? = mutex.withLock { stored }

    override suspend fun save(session: StoredSession) {
        mutex.withLock { stored = session }
    }

    override suspend fun clear() {
        mutex.withLock { stored = null }
    }
}

/** How sessions are serialized inside a token store: JSON, times as ISO 8601 (exact to the nanosecond). */
internal object StoredSessionCoding {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    fun encode(session: StoredSession): ByteArray =
        json.encodeToString(Record.serializer(), Record.from(session)).encodeToByteArray()

    /** The session in [bytes]; throws [IllegalArgumentException] when they do not hold one. */
    fun decode(bytes: ByteArray): StoredSession {
        try {
            return json.decodeFromString(Record.serializer(), bytes.decodeToString(throwOnInvalidSequence = true)).toSession()
        } catch (error: SerializationException) {
            throw IllegalArgumentException("Not a stored session", error)
        } catch (error: DateTimeParseException) {
            throw IllegalArgumentException("Not a stored session", error)
        } catch (error: CharacterCodingException) {
            throw IllegalArgumentException("Not a stored session", error)
        }
    }

    @Serializable
    private data class Record(
        @SerialName("accessToken") val accessToken: String,
        @SerialName("refreshToken") val refreshToken: String,
        @SerialName("accessTokenExpiresAt") val accessTokenExpiresAt: String,
        @SerialName("refreshTokenExpiresAt") val refreshTokenExpiresAt: String,
        @SerialName("user") val user: UserRecord,
        @SerialName("serverTime") val serverTime: ServerTimeRecord? = null,
    ) {
        fun toSession() = StoredSession(
            accessToken = accessToken,
            refreshToken = refreshToken,
            accessTokenExpiresAt = Instant.parse(accessTokenExpiresAt),
            refreshTokenExpiresAt = Instant.parse(refreshTokenExpiresAt),
            user = user.toUser(),
            serverTime = serverTime?.toObservation(),
        )

        companion object {
            fun from(session: StoredSession) = Record(
                accessToken = session.accessToken,
                refreshToken = session.refreshToken,
                accessTokenExpiresAt = session.accessTokenExpiresAt.toString(),
                refreshTokenExpiresAt = session.refreshTokenExpiresAt.toString(),
                user = UserRecord.from(session.user),
                serverTime = session.serverTime?.let(ServerTimeRecord::from),
            )
        }
    }

    @Serializable
    private data class UserRecord(
        @SerialName("id") val id: String,
        @SerialName("email") val email: String,
        @SerialName("createdAt") val createdAt: String? = null,
        @SerialName("firstLoginAt") val firstLoginAt: String? = null,
        @SerialName("trialEndsAt") val trialEndsAt: String? = null,
    ) {
        fun toUser() = BackendUser(
            id = id,
            email = email,
            createdAt = createdAt?.let(Instant::parse),
            firstLoginAt = firstLoginAt?.let(Instant::parse),
            trialEndsAt = trialEndsAt?.let(Instant::parse),
        )

        companion object {
            fun from(user: BackendUser) = UserRecord(
                id = user.id,
                email = user.email,
                createdAt = user.createdAt?.toString(),
                firstLoginAt = user.firstLoginAt?.toString(),
                trialEndsAt = user.trialEndsAt?.toString(),
            )
        }
    }

    @Serializable
    private data class ServerTimeRecord(
        @SerialName("serverTime") val serverTime: String,
        @SerialName("receivedAt") val receivedAt: String,
    ) {
        fun toObservation() = ServerTimeObservation(Instant.parse(serverTime), Instant.parse(receivedAt))

        companion object {
            fun from(observation: ServerTimeObservation) =
                ServerTimeRecord(observation.serverTime.toString(), observation.receivedAt.toString())
        }
    }
}
