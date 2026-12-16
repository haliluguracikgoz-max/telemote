package app.telemote.backend

import app.cash.turbine.test
import java.io.IOException
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTest {
    @Test
    fun storedUserReadsTheStoreWithoutNetwork() = backendTest {
        FakeServer { Fixture.response(500) }.use { server ->
            assertEquals(Fixture.user, server.client(InMemoryTokenStore(Fixture.session())).storedUser())
            assertNull(server.client().storedUser())
            val stale = Fixture.session(refreshExpiresAt = Fixture.now.minusSeconds(1))
            assertNull(server.client(InMemoryTokenStore(stale)).storedUser())
            assertTrue(server.requests.isEmpty())
        }
    }

    @Test
    fun callsWithoutASessionThrowNotSignedIn() = backendTest {
        FakeServer { Fixture.response(204) }.use { server ->
            val client = server.client()

            assertEquals(BackendError.NotSignedIn, backendError { client.currentUser() })
            assertEquals(BackendError.NotSignedIn, backendError { client.deleteAccount() })
            assertEquals(BackendError.NotSignedIn, backendError { client.refreshSession() })
            assertTrue(server.requests.isEmpty())
        }
    }

    @Test
    fun currentUserSendsTheAccessToken() = backendTest {
        FakeServer { Fixture.meResponse() }.use { server ->
            val user = server.client(InMemoryTokenStore(Fixture.session())).currentUser()

            assertEquals(Fixture.user, user)
            val request = server.requests.single()
            assertEquals("GET", request.method)
            assertEquals(server.url("/v1/me"), request.url.toString())
            assertEquals("Bearer access-1", request.headers["Authorization"])
            assertEquals(0L, request.bodySize)
        }
    }

    @Test
    fun currentUserRecordsTheUserAndTheServerClock() = backendTest {
        val olderUser = BackendUser(id = "user-1", email = "user@example.com")
        val store = InMemoryTokenStore(Fixture.session(user = olderUser))
        FakeServer { Fixture.meResponse() }.use { server ->
            val client = server.client(store)

            client.sessionChanges.test {
                client.currentUser()

                val stored = checkNotNull(store.load())
                assertEquals(Fixture.user, stored.user)
                assertEquals(Fixture.observation, stored.serverTime)
                assertEquals("access-1", stored.accessToken)
                assertEquals(Fixture.observation, client.storedServerTime())
                assertEquals(SessionChange.Synced(Fixture.user, Fixture.observation), awaitItem())
            }
        }
    }

    @Test
    fun signOutClearsTheSessionAndRevokesItOnTheServer() = backendTest {
        val store = InMemoryTokenStore(Fixture.session())
        FakeServer { Fixture.response(204) }.use { server ->
            val client = server.client(store)

            client.sessionChanges.test {
                client.signOut()

                assertNull(store.load())
                val request = server.requests.single()
                assertEquals("POST", request.method)
                assertEquals("/v1/auth/logout", request.url.encodedPath)
                assertEquals("Bearer access-1", request.headers["Authorization"])
                assertEquals(SessionChange.SignedOut(SignOutReason.UserInitiated), awaitItem())
            }
        }
    }

    @Test
    fun signOutWithAnExpiredAccessTokenRefreshesOnceToRevoke() = backendTest {
        val store = InMemoryTokenStore(Fixture.session())
        FakeServer { request ->
            val authorization = request.headers["Authorization"].orEmpty()
            when {
                request.url.encodedPath == "/v1/auth/refresh" -> Fixture.sessionResponse("access-2", "refresh-2")
                request.url.encodedPath == "/v1/auth/logout" && authorization == "Bearer access-2" -> Fixture.response(204)
                else -> Fixture.errorResponse(401, "unauthorized")
            }
        }.use { server ->
            server.client(store).signOut()

            assertEquals(listOf("/v1/auth/logout", "/v1/auth/refresh", "/v1/auth/logout"), server.requests.map { it.url.encodedPath })
            assertEquals("Bearer access-2", server.requests.last().headers["Authorization"])
            assertNull(store.load())
        }
    }

    @Test
    fun signOutOfflineStillClearsTheSession() = backendTest {
        val store = InMemoryTokenStore(Fixture.session())
        val closed = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
        FakeServer { closed }.use { server ->
            val client = server.client(store)

            client.signOut()

            assertNull(store.load())
            assertNull(client.storedUser())
        }
    }

    @Test
    fun signOutClearsAStoreThatCannotBeRead() = backendTest {
        val store = UnreadableStore()
        FakeServer { Fixture.response(204) }.use { server ->
            val client = server.client(store)

            client.sessionChanges.test {
                assertNull(client.storedUser())
                client.signOut()

                assertTrue(store.cleared)
                assertTrue(server.requests.isEmpty())
                assertEquals(SessionChange.SignedOut(SignOutReason.UserInitiated), awaitItem())
            }
        }
    }

    @Test
    fun signOutWithoutASessionDoesNothing() = backendTest {
        FakeServer { Fixture.response(204) }.use { server ->
            val client = server.client()

            client.sessionChanges.test {
                client.signOut()

                assertTrue(server.requests.isEmpty())
                expectNoEvents()
            }
        }
    }

    @Test
    fun aStoreThatCannotBeWrittenKeepsTheSessionInMemory() = backendTest {
        val store = UnreadableStore()
        FakeServer { request ->
            if (request.url.encodedPath == "/v1/me") Fixture.meResponse() else Fixture.sessionResponse("access-1", "refresh-1")
        }.use { server ->
            val client = server.client(store)

            client.verifyEmailCode("user@example.com", "123456")

            assertEquals(Fixture.user, client.currentUser())
            assertEquals("Bearer access-1", server.sentRequests("/v1/me").single().headers["Authorization"])
        }
    }

    @Test
    fun deleteAccountClearsTheSession() = backendTest {
        val store = InMemoryTokenStore(Fixture.session())
        FakeServer { Fixture.response(204) }.use { server ->
            val client = server.client(store)

            client.sessionChanges.test {
                client.deleteAccount()

                val request = server.requests.single()
                assertEquals("DELETE", request.method)
                assertEquals("/v1/me", request.url.encodedPath)
                assertEquals("Bearer access-1", request.headers["Authorization"])
                assertNull(store.load())
                assertEquals(SessionChange.SignedOut(SignOutReason.AccountDeleted), awaitItem())
            }
        }
    }

    @Test
    fun aFailedDeletionKeepsTheSession() = backendTest {
        val store = InMemoryTokenStore(Fixture.session())
        FakeServer { Fixture.errorResponse(500, "internal_error") }.use { server ->
            val error = backendError { server.client(store).deleteAccount() }

            assertEquals(BackendError.Server(500), error)
            assertEquals(Fixture.session(), store.load())
        }
    }

    @Test
    fun endpointsKeepTheBasePath() = backendTest {
        FakeServer { Fixture.meResponse() }.use { server ->
            server.client(InMemoryTokenStore(Fixture.session()), basePath = "/prefix/").currentUser()

            assertEquals(server.url("/prefix/v1/me"), server.requests.single().url.toString())
        }
    }

    @Test
    fun descriptionsNeverContainSecrets() {
        val session = Fixture.session(access = "secret-access", refresh = "secret-refresh")
        val texts = listOf(session.toString(), session.user.toString(), BackendException(BackendError.InvalidEmail).toString())
        for (text in texts) {
            assertFalse(text, text.contains("secret-access"))
            assertFalse(text, text.contains("secret-refresh"))
            assertFalse(text, text.contains("user@example.com"))
        }
    }

    @Test
    fun storedSessionsRoundTripThroughTheirCoding() {
        val session = Fixture.session(serverTime = Fixture.observation)
        assertEquals(session, StoredSessionCoding.decode(StoredSessionCoding.encode(session)))
        val precise = Fixture.session(accessExpiresAt = Fixture.now.plusNanos(123_456_789))
        assertEquals(precise, StoredSessionCoding.decode(StoredSessionCoding.encode(precise)))
    }

    @Test
    fun sessionsWithoutOptionalFieldsDecode() {
        val json = """{"accessToken":"a","accessTokenExpiresAt":"2027-01-15T08:10:00Z","refreshToken":"r",""" +
            """"refreshTokenExpiresAt":"2027-01-16T08:00:00Z","user":{"email":"user@example.com","id":"user-1"},"future":1}"""

        val session = StoredSessionCoding.decode(json.encodeToByteArray())

        assertEquals(BackendUser(id = "user-1", email = "user@example.com"), session.user)
        assertEquals(Fixture.now.plusSeconds(600), session.accessTokenExpiresAt)
        assertNull(session.serverTime)
    }

    @Test
    fun unreadableSessionsDoNotDecode() {
        val inputs = listOf("", "{", "[]", """{"accessToken":"a"}""", """{"accessToken":"a","accessTokenExpiresAt":"soon",""" +
            """"refreshToken":"r","refreshTokenExpiresAt":"2027-01-16T08:00:00Z","user":{"email":"e","id":"i"}}""")
        for (input in inputs) {
            val failed = runCatching { StoredSessionCoding.decode(input.encodeToByteArray()) }.exceptionOrNull()
            assertTrue(input, failed is IllegalArgumentException)
        }
        val invalidUtf8 = runCatching { StoredSessionCoding.decode(byteArrayOf(0xC3.toByte(), 0x28)) }.exceptionOrNull()
        assertTrue(invalidUtf8 is IllegalArgumentException)
    }
}

/** A store the Keystore cannot open now: reads and writes fail, clearing works. */
private class UnreadableStore : TokenStore {
    @Volatile
    var cleared = false

    override suspend fun load(): StoredSession? = throw IOException("The session key is unavailable")

    override suspend fun save(session: StoredSession) {
        throw IOException("The session key is unavailable")
    }

    override suspend fun clear() {
        cleared = true
    }
}
