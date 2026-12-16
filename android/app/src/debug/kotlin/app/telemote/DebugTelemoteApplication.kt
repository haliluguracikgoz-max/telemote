package app.telemote

import app.telemote.approot.AppEnvironment
import app.telemote.approot.LiveOverrides
import app.telemote.backend.BackendClient
import app.telemote.backend.BackendConfiguration
import app.telemote.backend.BackendUser
import app.telemote.backend.InMemoryTokenStore
import app.telemote.backend.StoredSession
import app.telemote.entitlements.StubPurchaseProvider
import java.io.File
import java.time.Duration
import java.time.Instant

/**
 * The application of debug builds (src/debug/AndroidManifest.xml): the live app, or a local account
 * for manual checks on an emulator, which needs no emailed code (the role of the iOS app's DEBUG
 * launch options). The local account is on when the app's files hold [LOCAL_ACCOUNT_FILE]:
 * `adb shell run-as app.telemote sh -c "mkdir -p files && touch files/debug-local-account"`, then
 * restart the app; deleting the file turns it off. Its session lives in memory and never reaches the
 * backend (every backend call fails before the network, as offline); purchases come from the stub
 * store, and TVs, discovery and the Demo TV are the real ones. Release builds have no such switch.
 */
class DebugTelemoteApplication : TelemoteApplication() {
    override fun makeEnvironment(): AppEnvironment {
        if (!File(filesDir, LOCAL_ACCOUNT_FILE).exists()) return super.makeEnvironment()
        val backend = BackendClient(
            // Not a URL: each call fails at once with InvalidConfiguration.
            BackendConfiguration(baseUrl = "", appVersion = BuildConfig.VERSION_NAME, build = BuildConfig.VERSION_CODE.toString()),
            InMemoryTokenStore(localSession(Instant.now())),
        )
        return AppEnvironment.live(this, LiveOverrides(backend = backend, purchases = StubPurchaseProvider()))
    }

    private companion object {
        /** The marker file under `filesDir` that turns the local account on. */
        const val LOCAL_ACCOUNT_FILE = "debug-local-account"

        /** A session for a made-up account whose free day starts at launch. */
        fun localSession(now: Instant): StoredSession {
            val later = now.plus(Duration.ofDays(365))
            return StoredSession(
                accessToken = "local",
                refreshToken = "local",
                accessTokenExpiresAt = later,
                refreshTokenExpiresAt = later,
                user = BackendUser(
                    id = "local-account",
                    email = "local@example.com",
                    createdAt = now,
                    firstLoginAt = now,
                    trialEndsAt = now.plus(Duration.ofHours(24)),
                ),
            )
        }
    }
}
