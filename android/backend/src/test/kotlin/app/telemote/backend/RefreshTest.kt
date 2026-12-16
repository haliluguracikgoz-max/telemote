package app.telemote.backend

import app.cash.turbine.test
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RefreshTest {
    @Test
    fun concurrentUnauthorizedCallsShareOneRefresh() = backendTest {
        val gate = Gate()
        val refreshes = AtomicInteger()
        val store = InMemoryTokenStore(Fixture.session())
        FakeServer { request ->
            when (request.url.encodedPath) {
                "/v1/me" ->
                    if (request.headers["Authorization"] == "Bearer access-2") {
                        Fixture.meResponse()
                    } else {
                        Fixture.errorResponse(401, "unauthorized")
                    }
                "/v1/auth/refresh" -> {
                    refreshes.incrementAndGet()
                    gate.await()
                    Fixture.sessionResponse("access-2", "refresh-2")
                }
                else -> Fixture.response(404)
            }
        }.use { server ->
            val client = server.client(store)

            val calls = List(5) { async(Dispatchers.IO) { client.currentUser() } }
            // Hold the refresh until every call has seen its 401.
            val piledUp = waitUntil { server.sentRequests("/v1/me").size == 5 && refreshes.get() == 1 }
            gate.open()
            val users = calls.awaitAll()

            assertTrue(piledUp)
            assertEquals(List(5) { Fixture.user }, users)
            assertEquals(1, refreshes.get())
            assertEquals(10, server.sentRequests("/v1/me").size)
            val stored = checkNotNull(store.load())
            assertEquals("access-2", stored.accessToken)
            assertEquals("refresh-2", stored.refreshToken)
            assertEquals("""{"refreshToken":"refresh-1"}""", server.sentRequests("/v1/auth/refresh").single().text)
        }
    }

    @Test
    fun anExpiredAccessTokenIsRefreshedBeforeTheCall() = backendTest {
        val store = InMemoryTokenStore(Fixture.session(accessExpiresAt = Fixture.now.minusSeconds(1)))
        FakeServer { request ->
            when {
                request.url.encodedPath == "/v1/auth/refresh" -> Fixture.sessionResponse("access-2", "refresh-2")
                request.url.encodedPath == "/v1/me" && request.headers["Authorization"] == "Bearer access-2" ->
                    Fixture.meResponse()
                else -> Fixture.errorResponse(401, "unauthorized")
            }
        }.use { server ->
            val user = server.client(store).currentUser()

            assertEquals(Fixture.user, user)
            assertEquals(listOf("/v1/auth/refresh", "/v1/me"), server.requests.map { it.url.encodedPath })
            assertEquals("refresh-2", store.load()?.refreshToken)
        }
    }

    @Test
    fun anAccessTokenInsideTheLeewayIsRefreshedFirst() = backendTest {
        val store = InMemoryTokenStore(Fixture.session(accessExpiresAt = Fixture.now.plusSeconds(30)))
        FakeServer { request ->
            if (request.url.encodedPath == "/v1/auth/refresh") Fixture.sessionResponse("access-2", "refresh-2") else Fixture.meResponse()
        }.use { server ->
            server.client(store).currentUser()

            assertEquals(listOf("/v1/auth/refresh", "/v1/me"), server.requests.map { it.url.encodedPath })
        }
    }

    @Test
    fun aRejectedRefreshSignsOut() = backendTest {
        val store = InMemoryTokenStore(Fixture.session())
        FakeServer { request ->
            if (request.url.encodedPath == "/v1/auth/refresh") {
                Fixture.errorResponse(401, "invalid_refresh_token")
            } else {
                Fixture.errorResponse(401, "unauthorized")
            }
        }.use { server ->
            val client = server.client(store)

            client.sessionChanges.test {
                assertEquals(BackendError.SessionExpired, backendError { client.currentUser() })

                assertNull(store.load())
                assertNull(client.storedUser())
                assertEquals(SessionChange.SignedOut(SignOutReason.SessionExpired), awaitItem())
                assertEquals(BackendError.NotSignedIn, backendError { client.currentUser() })
            }
        }
    }

    @Test
    fun anOfflineRefreshKeepsTheSession() = backendTest {
        val store = InMemoryTokenStore(Fixture.session())
        val closed = MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build()
        FakeServer { request ->
            if (request.url.encodedPath == "/v1/me") Fixture.errorResponse(401, "unauthorized") else closed
        }.use { server ->
            val error = backendError { server.client(store).currentUser() }

            assertEquals(BackendError.Offline, error)
            assertEquals(Fixture.session(), store.load())
        }
    }

    @Test
    fun aSecondUnauthorizedAnswerEndsTheSession() = backendTest {
        val store = InMemoryTokenStore(Fixture.session())
        FakeServer { request ->
            if (request.url.encodedPath == "/v1/auth/refresh") {
                Fixture.sessionResponse("access-2", "refresh-2")
            } else {
                Fixture.errorResponse(401, "unauthorized")
            }
        }.use { server ->
            val error = backendError { server.client(store).currentUser() }

            assertEquals(BackendError.SessionExpired, error)
            assertNull(store.load())
        }
    }

    @Test
    fun refreshSessionRotatesTheStoredTokens() = backendTest {
        val store = InMemoryTokenStore(Fixture.session())
        FakeServer { Fixture.sessionResponse("access-2", "refresh-2") }.use { server ->
            val client = server.client(store)

            client.sessionChanges.test {
                val user = client.refreshSession()

                assertEquals(Fixture.user, user)
                val stored = checkNotNull(store.load())
                assertEquals("refresh-2", stored.refreshToken)
                assertEquals(Fixture.observation, stored.serverTime)
                assertNull(server.requests.first().headers["Authorization"])
                assertEquals(SessionChange.Synced(Fixture.user, Fixture.observation), awaitItem())
            }
        }
    }

    @Test
    fun aRefreshWithoutServerTimeKeepsTheLastObservation() = backendTest {
        val answer = """{"accessToken":"access-2","accessTokenExpiresIn":900,"refreshToken":"refresh-2",""" +
            """"refreshTokenExpiresIn":60,"user":${Fixture.USER_JSON}}"""
        val earlier = ServerTimeObservation(serverTime = Fixture.now, receivedAt = Fixture.now.minusSeconds(60))
        val store = InMemoryTokenStore(Fixture.session(serverTime = earlier))
        FakeServer { Fixture.response(200, answer) }.use { server ->
            server.client(store).refreshSession()

            val stored = checkNotNull(store.load())
            assertEquals("refresh-2", stored.refreshToken)
            assertEquals(earlier, stored.serverTime)
        }
    }

    @Test
    fun aRefreshThatFinishesAfterSignOutIsDropped() = backendTest {
        val gate = Gate()
        val store = InMemoryTokenStore(Fixture.session())
        FakeServer { request ->
            if (request.url.encodedPath == "/v1/auth/refresh") {
                gate.await()
                Fixture.sessionResponse("access-2", "refresh-2")
            } else {
                Fixture.response(204)
            }
        }.use { server ->
            val client = server.client(store)

            val refresh = async(Dispatchers.IO) { runCatching { client.refreshSession() } }
            val started = waitUntil { server.sentRequests("/v1/auth/refresh").isNotEmpty() }
            client.signOut()
            gate.open()
            val outcome = refresh.await()

            assertTrue(started)
            assertEquals(BackendError.NotSignedIn, (outcome.exceptionOrNull() as? BackendException)?.error)
            assertNull(store.load())
            assertNull(client.storedUser())
        }
    }

    @Test
    fun aSignInDuringARefreshKeepsTheNewSession() = backendTest {
        val gate = Gate()
        val store = InMemoryTokenStore(Fixture.session())
        FakeServer { request ->
            when (request.url.encodedPath) {
                "/v1/auth/refresh" -> {
                    gate.await()
                    Fixture.sessionResponse("access-2", "refresh-2")
                }
                "/v1/auth/email/verify" -> Fixture.sessionResponse("access-9", "refresh-9")
                else -> Fixture.response(404)
            }
        }.use { server ->
            val client = server.client(store)

            val refresh = async(Dispatchers.IO) { client.refreshSession() }
            val started = waitUntil { server.sentRequests("/v1/auth/refresh").isNotEmpty() }
            client.verifyEmailCode("user@example.com", "123456")
            gate.open()
            val user = refresh.await()

            assertTrue(started)
            assertEquals(Fixture.user, user)
            val stored = checkNotNull(store.load())
            assertEquals("access-9", stored.accessToken)
            assertEquals("refresh-9", stored.refreshToken)
        }
    }
}
