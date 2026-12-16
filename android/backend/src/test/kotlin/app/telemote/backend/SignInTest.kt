package app.telemote.backend

import app.cash.turbine.test
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SignInTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    @Test
    fun startSendsTheDocumentedRequest() = backendTest {
        val answer = """{"resendAfterSeconds":45,"expiresInSeconds":600,"codeLength":6}"""
        FakeServer { Fixture.response(202, answer) }.use { server ->
            val delivery = server.client().startEmailSignIn("  User@Example.com \n", "tr-TR")

            assertEquals(EmailCodeDelivery(resendAfterSeconds = 45, expiresInSeconds = 600, codeLength = 6), delivery)
            val request = server.requests.single()
            assertEquals("POST", request.method)
            assertEquals(server.url("/v1/auth/email/start"), request.url.toString())
            assertEquals("application/json", request.headers["Content-Type"])
            assertEquals("application/json", request.headers["Accept"])
            assertNull(request.headers["Authorization"])
            assertEquals(json("""{"email":"User@Example.com","locale":"tr-TR"}"""), json(request.text))
        }
    }

    @Test
    fun startLeavesOutAMissingLocale() = backendTest {
        FakeServer { Fixture.response(202, "{}") }.use { server ->
            server.client().startEmailSignIn("a@b.co", null)

            assertEquals(json("""{"email":"a@b.co"}"""), json(server.requests.single().text))
        }
    }

    @Test
    fun startFallsBackToDocumentedDefaults() = backendTest {
        FakeServer { Fixture.response(202, """{"codeLength":99}""") }.use { server ->
            val delivery = server.client().startEmailSignIn("a@b.co", null)

            assertEquals(EmailCodeDelivery(resendAfterSeconds = 60, expiresInSeconds = 600, codeLength = 6), delivery)
        }
    }

    @Test
    fun startThrowsTypedErrors() = backendTest {
        val limited = Fixture.errorResponse(
            429,
            "rate_limited",
            details = """{"retryAfterSeconds":42}""",
            headers = mapOf("Retry-After" to "42"),
        )
        FakeServer { limited }.use { server ->
            val error = backendError { server.client().startEmailSignIn("a@b.co", "en") }

            assertEquals(BackendError.RateLimited(retryAfterSeconds = 42), error)
        }
    }

    @Test
    fun verifyStoresTheSessionAndReportsSignedIn() = backendTest {
        val store = InMemoryTokenStore()
        FakeServer { Fixture.sessionResponse("access-1", "refresh-1", isNewUser = true) }.use { server ->
            val client = server.client(store)

            client.sessionChanges.test {
                val result = client.verifyEmailCode("user@example.com", "123456")

                assertEquals(SignInResult(Fixture.user, isNewUser = true), result)
                val stored = checkNotNull(store.load())
                assertEquals("access-1", stored.accessToken)
                assertEquals("refresh-1", stored.refreshToken)
                assertEquals(Fixture.now.plusSeconds(900), stored.accessTokenExpiresAt)
                assertEquals(Fixture.now.plusSeconds(7_776_000), stored.refreshTokenExpiresAt)
                assertEquals(Fixture.observation, stored.serverTime)
                assertEquals(Fixture.user, client.storedUser())
                assertEquals(5.seconds, client.storedServerTime()?.offset)
                assertEquals(SessionChange.SignedIn(Fixture.user), awaitItem())
                assertEquals(SessionChange.Synced(Fixture.user, Fixture.observation), awaitItem())
            }

            val request = server.requests.single()
            assertEquals("/v1/auth/email/verify", request.url.encodedPath)
            val expected = """{"email":"user@example.com","code":"123456",""" +
                """"client":{"platform":"android","appVersion":"1.2.3","build":"45"}}"""
            assertEquals(json(expected), json(request.text))
        }
    }

    @Test
    fun malformedDatesAreDroppedWithoutFailingTheSignIn() = backendTest {
        val answer = """{"accessToken":"a","accessTokenExpiresIn":900,"refreshToken":"r","refreshTokenExpiresIn":60,""" +
            """"user":{"id":"user-1","email":"user@example.com","createdAt":null,"firstLoginAt":12,""" +
            """"trialEndsAt":"tomorrow"},"serverTime":"2027-01-15 08:00"}"""
        FakeServer { Fixture.response(200, answer) }.use { server ->
            val client = server.client()

            client.sessionChanges.test {
                val result = client.verifyEmailCode("user@example.com", "123456")

                assertEquals(BackendUser(id = "user-1", email = "user@example.com"), result.user)
                assertNull(client.storedServerTime())
                client.signOut()
                assertEquals(SessionChange.SignedIn(result.user), awaitItem())
                assertEquals(SessionChange.SignedOut(SignOutReason.UserInitiated), awaitItem())
            }
        }
    }

    @Test
    fun isoDatesParseWithAndWithoutFractionalSeconds() {
        assertEquals(Fixture.trialEndsAt, Wire.date("2026-12-14T10:00:00Z"))
        assertEquals(Fixture.trialEndsAt, Wire.date("2026-12-14T10:00:00.000Z"))
        assertEquals(Fixture.trialEndsAt, Wire.date("2026-12-14T12:00:00+02:00"))
        assertNull(Wire.date("2026-12-14"))
        assertNull(Wire.date(""))
    }

    @Test
    fun verifyRejectsASessionWithoutTokens() = backendTest {
        val store = InMemoryTokenStore()
        FakeServer { Fixture.sessionResponse("", "refresh-1") }.use { server ->
            val error = backendError { server.client(store).verifyEmailCode("user@example.com", "123456") }

            assertEquals(BackendError.InvalidResponse, error)
            assertNull(store.load())
        }
    }

    @Test
    fun verifyThrowsTypedErrors() = backendTest {
        val threeLeft = """{"attemptsRemaining":3}"""
        val malformed = """{"attemptsRemaining":"x"}"""
        val cases = listOf(
            Fixture.errorResponse(400, "invalid_code", details = threeLeft) to BackendError.InvalidCode(3),
            Fixture.errorResponse(400, "invalid_code", details = malformed) to BackendError.InvalidCode(null),
            Fixture.errorResponse(410, "code_expired") to BackendError.CodeExpired,
            Fixture.errorResponse(429, "too_many_attempts") to BackendError.TooManyAttempts,
            Fixture.errorResponse(400, "invalid_email") to BackendError.InvalidEmail,
        )
        for ((response, expected) in cases) {
            val store = InMemoryTokenStore()
            FakeServer { response }.use { server ->
                val error = backendError { server.client(store).verifyEmailCode("user@example.com", "000000") }

                assertEquals(expected, error)
                assertNull(store.load())
            }
        }
    }
}
