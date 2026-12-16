// Ported from ios/Packages/Protocols/Tests/AndroidTVRemoteTests/MockTVIntegrationTests.swift.
package app.telemote.protocols.androidtv

import app.telemote.core.Bytes
import app.telemote.core.Capability
import app.telemote.core.CodeFormat
import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.DeviceCredentials
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.KeyAction
import app.telemote.core.PairingInteraction
import app.telemote.core.PairingPrompt
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.transport.ClientIdentityProviding
import app.telemote.transport.testing.Fixtures
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable

/**
 * End to end against the mock TV (`tools/mock-tvs/androidtv`, Node >= 22) over real TLS with the
 * mock's TEST-ONLY client certificates. They run when `TELEMOTE_INTEGRATION=1` (CI sets it):
 *
 *     $env:TELEMOTE_INTEGRATION = "1"; & android/gw.ps1 -Tag androidtv :protocols:androidtv:test
 *
 * Each test starts its own mock and stops it at the end.
 */
@EnabledIfEnvironmentVariable(named = "TELEMOTE_INTEGRATION", matches = "1")
@Timeout(value = 1, unit = TimeUnit.MINUTES)
class MockTvIntegrationTest {
    /** Types the code the mock shows: the check byte from both certificates, then the fixed nonce. */
    private class MockTvPairing(private val identities: ClientIdentityProviding) : PairingInteraction {
        override suspend fun show(prompt: PairingPrompt) {}

        override suspend fun requestCode(format: CodeFormat, attempt: Int): String {
            val client = identities.identity(AndroidTvAdapter.CLIENT_IDENTITY_LABEL, "Telemote")
            val server = Fixtures.pemCertificate(MockAndroidTv.SERVER_CERTIFICATE)
            val alpha = PairingSecret.alpha(client.certificateDer, server, MockAndroidTv.NONCE)
            return (Bytes.of(alpha.unsigned(0)) + MockAndroidTv.NONCE).hex()
        }

        override suspend fun finish() {}
    }

    private suspend fun eventually(condition: suspend () -> Boolean) {
        withTimeout(10.seconds) {
            while (!condition()) delay(20.milliseconds)
        }
    }

    private fun JsonObject.text(vararg path: String): String? {
        var node: JsonObject = this
        for (key in path.dropLast(1)) node = node[key] as? JsonObject ?: return null
        return node[path.last()]?.jsonPrimitive?.content
    }

    @Test
    fun pairsControlsAndReconnects() = runBlocking {
        MockAndroidTv.start().use { mock ->
            val store = InMemoryCredentialStore()
            val identities = PemClientIdentityProvider("tools/mock-tvs/androidtv/certs/client-a")
            val dependencies = mock.dependencies(identities, store)
            val controller = AndroidTvAdapter.makeController(mock.device, dependencies)

            controller.connect(MockTvPairing(identities))
            val state = controller.state.value
            assertEquals(ConnectionState.Connected, state.connection)
            val expected = setOf(Capability.Dpad, Capability.Keyboard, Capability.AppLaunch, Capability.Volume)
            assertTrue(state.capabilities.containsAll(expected), "${state.capabilities}")
            assertNotNull(store.credentials(mock.device.id)?.pinnedCertificateSha256)

            controller.perform(Command.LaunchApp("com.google.android.youtube.tv"))
            eventually { controller.state.value.foregroundAppId == "com.google.android.youtube.tv" }
            val before = state.volume?.level
            if (before != null && before < 100) {
                controller.perform(Command.Key(RemoteKey.VolumeUp, KeyAction.Tap))
                eventually { controller.state.value.volume?.level != before }
            }
            // Without VOICE the mock's SEARCH key opens a search field.
            controller.perform(Command.Key(RemoteKey.Search, KeyAction.Tap))
            eventually { controller.state.value.isTextInputFocused }
            controller.perform(Command.Text("stranger"))
            // The mock checks the IME counters: the text arrives only with the right ones.
            eventually { mock.status().text("textField", "value") == "stranger" }
            assertEquals("com.google.android.youtube.tv", mock.status().text("currentApp"))
            controller.disconnect()
            assertEquals(ConnectionState.Disconnected, controller.state.value.connection)

            // Stored credentials: a new controller connects without pairing, with the pinned certificate.
            val again = AndroidTvAdapter.makeController(mock.device, dependencies)
            again.connect(null)
            assertEquals(ConnectionState.Connected, again.state.value.connection)
            again.disconnect()
            assertTrue(identities.deletedLabels.isEmpty())
        }
    }

    /**
     * A certificate the mock never paired with, and credentials that say it did. Node's TLS server
     * checks client certificates after the handshake and then closes without an alert, like a TV
     * that drops the connection. A paired TV stays paired: the adapter tries once more, then reports
     * `Unreachable` and deletes nothing. The TLS alert from a TV that forgot this remote is covered by
     * `ControllerReconnectTest` (§9, §16).
     */
    @Test
    fun aRefusalWithoutAnAlertIsNotLostPairing() = runBlocking {
        MockAndroidTv.start().use { mock ->
            val server = Fixtures.pemCertificate(MockAndroidTv.SERVER_CERTIFICATE).toByteArray()
            val pin = Bytes.wrap(MessageDigest.getInstance("SHA-256").digest(server))
            val paired = DeviceCredentials(
                pinnedCertificateSha256 = pin,
                extras = mapOf(CredentialKey.PAIRING to CredentialKey.PAIRING_VERSION),
            )
            val store = InMemoryCredentialStore(mapOf(mock.device.id to paired))
            val identities = PemClientIdentityProvider("tools/mock-tvs/androidtv/certs/client-b")
            val controller = AndroidTvAdapter.makeController(mock.device, mock.dependencies(identities, store))
            assertTvError(TVError.Unreachable) { controller.connect(null) }
            assertEquals(ConnectionState.Failed(TVError.Unreachable), controller.state.value.connection)
            assertEquals(paired, store.credentials(mock.device.id))
            assertTrue(identities.deletedLabels.isEmpty())
        }
    }
}
