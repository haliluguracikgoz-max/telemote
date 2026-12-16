package app.telemote.features.auth

import app.telemote.backend.BackendClient
import app.telemote.backend.BackendUser
import app.telemote.backend.EmailCodeDelivery
import app.telemote.backend.SessionChange
import app.telemote.backend.SignInResult
import kotlinx.coroutines.flow.Flow

/**
 * What the sign-in and session models need from the backend. [BackendClient] is the real one
 * ([asAuthService]); tests use a fake. Failures are [app.telemote.backend.BackendException]s.
 */
interface AuthService {
    /** The stored session's user, read without network access (cold start). */
    suspend fun storedUser(): BackendUser?

    /** Emails a sign-in code to [email], in the language [locale] (`en|fr|es|tr|ar`). */
    suspend fun startEmailSignIn(email: String, locale: String?): EmailCodeDelivery

    /** Trades the code for a session, which is stored before this returns. */
    suspend fun verifyEmailCode(email: String, code: String): SignInResult

    /** Refreshes the stored session and returns its user. */
    suspend fun refreshSession(): BackendUser

    /** Clears the local session, then revokes it on the server when reachable. */
    suspend fun signOut()

    /** Deletes the account on the server, then clears the local session. */
    suspend fun deleteAccount()

    /** Session starts and ends as they happen, including the server ending a session. */
    val sessionChanges: Flow<SessionChange>
}

/** This client as the sign-in and session models use it. */
fun BackendClient.asAuthService(): AuthService = BackendAuthService(this)

private class BackendAuthService(private val client: BackendClient) : AuthService {
    override suspend fun storedUser(): BackendUser? = client.storedUser()

    override suspend fun startEmailSignIn(email: String, locale: String?): EmailCodeDelivery =
        client.startEmailSignIn(email, locale)

    override suspend fun verifyEmailCode(email: String, code: String): SignInResult = client.verifyEmailCode(email, code)

    override suspend fun refreshSession(): BackendUser = client.refreshSession()

    override suspend fun signOut() = client.signOut()

    override suspend fun deleteAccount() = client.deleteAccount()

    override val sessionChanges: Flow<SessionChange>
        get() = client.sessionChanges
}
