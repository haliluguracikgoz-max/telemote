package app.telemote.features.auth

import app.telemote.backend.BackendError
import app.telemote.backend.BackendException
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AuthIssueTest {
    @Test
    fun backendErrorsMapToIssues() {
        val mapping = listOf(
            BackendError.InvalidEmail to AuthIssue.InvalidEmail,
            BackendError.InvalidCode(attemptsRemaining = 2) to AuthIssue.InvalidCode(attemptsRemaining = 2),
            BackendError.InvalidCode(attemptsRemaining = null) to AuthIssue.InvalidCode(attemptsRemaining = null),
            BackendError.CodeExpired to AuthIssue.CodeExpired,
            BackendError.TooManyAttempts to AuthIssue.TooManyAttempts,
            BackendError.RateLimited(retryAfterSeconds = 42) to AuthIssue.RateLimited(retryAfterSeconds = 42),
            BackendError.EmailUnavailable to AuthIssue.EmailUnavailable,
            BackendError.Offline to AuthIssue.Offline,
            BackendError.NotSignedIn to AuthIssue.SessionExpired,
            BackendError.SessionExpired to AuthIssue.SessionExpired,
            BackendError.Server(status = 500) to AuthIssue.Server,
            BackendError.PayloadTooLarge to AuthIssue.Server,
            BackendError.InvalidResponse to AuthIssue.Server,
            BackendError.InvalidConfiguration to AuthIssue.Server,
            BackendError.Cancelled to null,
        )
        for ((error, expected) in mapping) {
            assertEquals("$error", expected, AuthIssue.of(error))
            assertEquals("$error thrown", expected, AuthIssue.of(BackendException(error)))
        }
    }

    @Test
    fun otherErrorsAreServerIssuesAndCancellationIsSilent() {
        assertEquals(AuthIssue.Server, AuthIssue.of(IOException("unexpected")))
        assertEquals(AuthIssue.Server, AuthIssue.of(IllegalStateException()))
        assertNull(AuthIssue.of(CancellationException()))
    }
}
