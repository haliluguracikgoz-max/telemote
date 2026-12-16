@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.features.pairing

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.telemote.core.Bytes
import app.telemote.core.CodeFormat
import app.telemote.core.CredentialStore
import app.telemote.core.DeviceCredentials
import app.telemote.core.DeviceId
import app.telemote.core.InMemoryCredentialStore
import app.telemote.core.PairingPrompt
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.testing.FakeTVController
import app.telemote.core.testing.Suspension
import app.telemote.features.pairing.troubleshooting.TroubleshootingContext
import app.telemote.features.pairing.troubleshooting.TroubleshootingTestResult
import app.telemote.features.pairing.troubleshooting.TroubleshootingTopic
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingViewModelRecoveryTest {
    private fun TestScope.makeModel(
        controller: FakeTVController,
        credentials: CredentialStore? = null,
        timing: PairingTiming? = null,
    ) = PairingViewModel(controller, credentials, timing, screenScope())

    @Test
    fun `an unreachable TV fails with retry and help, and retry disconnects, then connects again`() = runTest {
        val controller = pairingController(fixtureDevice(TVProtocol.SamsungTizen)) { attempt, _ ->
            if (attempt == 1) throw TVError.Unreachable
        }
        val model = makeModel(controller)
        model.start()
        runCurrent()
        assertEquals(PairingFailure.Reason.Unreachable, model.phase.failure?.reason)
        assertEquals(listOf(PairingAction.TryAgain, PairingAction.Troubleshoot), model.phase.failure?.actions)
        val context = model.troubleshootingContext
        assertEquals(TroubleshootingContext.EntryPoint.Pairing, context.entryPoint)
        assertEquals(TVProtocol.SamsungTizen, context.tvProtocol)
        assertEquals(TVError.Unreachable, context.issue)

        model.retry()
        runCurrent()
        assertEquals(PairingPhase.Paired, model.phase)
        assertEquals(2, model.attemptCount)
        assertEquals(2, controller.connects.value)
        assertEquals(1, controller.disconnects.value)
        assertNull(model.troubleshootingContext.issue)
    }

    @Test
    fun `callbacks from a cancelled attempt never reach the screen`() = runTest {
        val staleCode = Recorder<TVError>()
        val firstAttemptResumes = Suspension()
        val secondAttemptFinishes = Suspension()
        val controller = pairingController(fixtureDevice(TVProtocol.AndroidTvRemote)) { attempt, pairing ->
            if (attempt == 1) {
                // An adapter that calls back after it was cancelled.
                withContext(NonCancellable) {
                    firstAttemptResumes.await()
                    pairing.show(PairingPrompt.AcceptOnTV)
                    try {
                        pairing.requestCode(CodeFormat.SIX_HEX, 1)
                    } catch (error: TVError) {
                        staleCode.append(error)
                    }
                }
                throw TVError.Unreachable
            }
            secondAttemptFinishes.await()
        }
        val model = makeModel(controller)
        model.start()
        runCurrent()
        assertEquals(1, controller.connects.value)
        model.cancel()
        assertEquals(PairingPhase.Cancelled, model.phase)
        model.retry()
        runCurrent()
        assertEquals(2, controller.connects.value)

        firstAttemptResumes.resume()
        runCurrent()
        assertEquals(listOf<TVError>(TVError.Cancelled), staleCode.values)
        assertEquals(PairingPhase.Connecting, model.phase)

        secondAttemptFinishes.resume()
        runCurrent()
        assertEquals(PairingPhase.Paired, model.phase)
    }

    @Test
    fun `unauthorized - Pair again keeps the stored keys and connects with them`() = runTest {
        val device = fixtureDevice(TVProtocol.LgWebOs)
        val stored = DeviceCredentials(clientKey = "stored-key", pinnedCertificateSha256 = Bytes.of(1, 2, 3))
        val store = InMemoryCredentialStore(mapOf(device.id to stored))
        val seen = Recorder<DeviceCredentials?>()
        val controller = pairingController(device) { attempt, pairing ->
            seen.append(store.credentials(device.id))
            if (attempt == 1) throw TVError.Unauthorized
            pairing.show(PairingPrompt.AcceptOnTV)
            pairing.finish()
        }
        val model = makeModel(controller, credentials = store)
        model.start()
        runCurrent()
        assertEquals(PairingAction.PairAgain, model.phase.failure?.primaryAction)

        model.pairAgain()
        runCurrent()
        assertEquals(PairingPhase.Paired, model.phase)
        assertEquals(listOf(stored, stored), seen.values)
        assertEquals(stored, store.credentials(device.id))
        assertEquals(2, model.attemptCount)
        assertEquals(1, controller.disconnects.value)
    }

    @Test
    fun `changed certificate - only Pair again forgets the pin, and it keeps the token`() = runTest {
        val device = fixtureDevice(TVProtocol.SamsungTizen)
        val stored = DeviceCredentials(
            token = "stored-token",
            pinnedCertificateSha256 = Bytes.of(1, 2, 3),
            extras = mapOf("pairing" to "1"),
        )
        val store = InMemoryCredentialStore(mapOf(device.id to stored))
        val seen = Recorder<DeviceCredentials?>()
        val controller = pairingController(device) { attempt, _ ->
            seen.append(store.credentials(device.id))
            if (attempt <= 2) throw TVError.CertificateChanged
        }
        val model = makeModel(controller, credentials = store)
        model.start()
        runCurrent()
        assertEquals(PairingFailure.Reason.CertificateChanged, model.phase.failure?.reason)
        assertEquals(PairingAction.PairAgain, model.phase.failure?.primaryAction)

        model.retry()
        runCurrent()
        assertEquals(2, model.attemptCount)
        assertNotNull(model.phase.failure)
        assertEquals(stored, store.credentials(device.id))

        model.pairAgain()
        runCurrent()
        assertEquals(PairingPhase.Paired, model.phase)
        val unpinned = stored.copy(pinnedCertificateSha256 = null)
        assertEquals(listOf(stored, stored, unpinned), seen.values)
        assertEquals(unpinned, store.credentials(device.id))
    }

    @Test
    fun `changed certificate - a pin stored with nothing else is deleted`() = runTest {
        val device = fixtureDevice(TVProtocol.SamsungTizen)
        val store = InMemoryCredentialStore(mapOf(device.id to DeviceCredentials(pinnedCertificateSha256 = Bytes.of(1, 2, 3))))
        val controller = pairingController(device) { attempt, _ ->
            if (attempt == 1) throw TVError.CertificateChanged
        }
        val model = makeModel(controller, credentials = store)
        model.start()
        runCurrent()
        assertNotNull(model.phase.failure)

        model.pairAgain()
        runCurrent()
        assertEquals(PairingPhase.Paired, model.phase)
        assertNull(store.credentials(device.id))
    }

    @Test
    fun `forgetting the pin leaves a TV without a pin, or without credentials, untouched`() = runTest {
        val device = fixtureDevice(TVProtocol.LgWebOs)
        val keyOnly = DeviceCredentials(clientKey = "stored-key")
        val store = InMemoryCredentialStore(mapOf(device.id to keyOnly))
        store.forgetCertificatePin(device.id)
        assertEquals(keyOnly, store.credentials(device.id))

        val other = DeviceId("bedroom")
        store.forgetCertificatePin(other)
        assertNull(store.credentials(other))
    }

    @Test
    fun `Roku Limited mode tests again when the app returns to the foreground`() = runTest {
        val controller = pairingController(fixtureDevice(TVProtocol.RokuEcp)) { attempt, _ ->
            if (attempt == 1) throw TVError.LimitedMode
        }
        val model = makeModel(controller)
        model.start()
        runCurrent()
        assertEquals(PairingFailure.Reason.LimitedMode, model.phase.failure?.reason)
        assertEquals(TVBrandFamily.Roku, model.brand)

        model.appDidBecomeActive()
        runCurrent()
        assertEquals(PairingPhase.Paired, model.phase)
        assertEquals(2, model.attemptCount)
    }

    @Test
    fun `other failures wait for the user instead of retrying on foreground`() = runTest {
        val controller = pairingController(fixtureDevice(TVProtocol.SamsungTizen)) { _, _ ->
            throw TVError.PairingRejected
        }
        val model = makeModel(controller)
        model.start()
        runCurrent()
        assertNotNull(model.phase.failure)
        model.appDidBecomeActive()
        runCurrent()
        assertEquals(PairingFailure.Reason.Rejected, model.phase.failure?.reason)
        assertEquals(1, model.attemptCount)
    }

    @Test
    fun `a connection that never answers times out and closes`() = runTest {
        val neverAnswers = Suspension()
        val controller = pairingController(fixtureDevice(TVProtocol.RokuEcp)) { _, _ -> neverAnswers.await() }
        val model = makeModel(controller, timing = PairingTiming(acceptWindow = 60.seconds, connectTimeout = 5.seconds))
        model.start()
        runCurrent()
        advanceTimeBy(4.seconds)
        runCurrent()
        assertEquals(PairingPhase.Connecting, model.phase)
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(PairingFailure.Reason.TimedOut, model.phase.failure?.reason)
        assertEquals(1, controller.disconnects.value)
    }

    @Test
    fun `an adapter that reports a cancellation ends as cancelled, not as an error`() = runTest {
        val controller = pairingController(fixtureDevice(TVProtocol.AndroidTvRemote)) { _, _ -> throw TVError.Cancelled }
        val model = makeModel(controller)
        model.start()
        runCurrent()
        assertEquals(PairingPhase.Cancelled, model.phase)
    }

    @Test
    fun `an adapter's own coroutine timeout counts as a timeout, not as a cancellation`() = runTest {
        val controller = pairingController(fixtureDevice(TVProtocol.LgWebOs)) { _, _ ->
            withTimeout(2.seconds) { awaitCancellation() }
        }
        val model = makeModel(controller)
        model.start()
        runCurrent()
        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(PairingFailure.Reason.TimedOut, model.phase.failure?.reason)
    }

    @Test
    fun `start, retry and cancel are ignored when they do not apply`() = runTest {
        val tvAnswer = Suspension()
        val controller = pairingController(fixtureDevice(TVProtocol.SamsungTizen)) { _, pairing ->
            pairing.show(PairingPrompt.AcceptOnTV)
            tvAnswer.await()
        }
        val model = makeModel(controller)
        model.retry()
        model.cancel()
        model.pairAgain()
        assertEquals(PairingPhase.Idle, model.phase)

        model.start()
        model.start()
        runCurrent()
        assertNotNull(model.phase.countdown)
        model.retry()
        model.updateCode("123456")
        model.submitCode()
        assertNotNull(model.phase.countdown)
        assertEquals(1, model.attemptCount)

        tvAnswer.resume()
        runCurrent()
        assertEquals(PairingPhase.Paired, model.phase)
        model.cancel()
        assertEquals(PairingPhase.Paired, model.phase)
        assertEquals(0, controller.disconnects.value)
    }

    @Test
    fun `the connected TV is handed over once`() = runTest {
        val controller = pairingController(fixtureDevice(TVProtocol.RokuEcp)) { _, _ -> }
        val model = makeModel(controller)
        assertFalse(model.takeHandOff())
        model.start()
        runCurrent()
        assertTrue(model.takeHandOff())
        assertFalse(model.takeHandOff())
    }

    @Test
    fun `leaving the screen during an attempt closes the connection, and a paired TV stays connected`() = runTest {
        val neverAnswers = Suspension()
        val pending = pairingController(fixtureDevice(TVProtocol.SamsungTizen)) { _, pairing ->
            pairing.show(PairingPrompt.AcceptOnTV)
            neverAnswers.await()
        }
        val paired = pairingController(fixtureDevice(TVProtocol.RokuEcp)) { _, _ -> }
        for ((controller, expectedDisconnects) in listOf(pending to 1, paired to 0)) {
            val store = ViewModelStore()
            val scope = screenScope()
            val factory = viewModelFactory { initializer { PairingViewModel(controller, null, null, scope) } }
            val model = ViewModelProvider.create(store, factory)[PairingViewModel::class]
            model.start()
            runCurrent()
            store.clear()
            runCurrent()
            assertEquals(expectedDisconnects, controller.disconnects.value)
        }
    }

    @Test
    fun `the troubleshooting center opens from a failure and retries pairing when a check passed`() = runTest {
        val controller = pairingController(fixtureDevice(TVProtocol.RokuEcp)) { attempt, _ ->
            if (attempt == 1) throw TVError.Unreachable
        }
        val checks = Recorder<TroubleshootingTopic>()
        val model = makeModel(controller)
        model.openTroubleshooting({ TroubleshootingTestResult.Passed }, hasLocalNetworkPermission = true)
        assertNull(model.troubleshooting.value)

        model.start()
        runCurrent()
        model.openTroubleshooting(
            { topic ->
                checks.append(topic)
                TroubleshootingTestResult.Passed
            },
            hasLocalNetworkPermission = false,
        )
        val center = model.troubleshooting.value
        assertNotNull(center)
        assertEquals(TroubleshootingContext.EntryPoint.Pairing, center?.context?.entryPoint)
        assertEquals(TVError.Unreachable, center?.context?.issue)
        assertFalse(center?.items.orEmpty().any { it.topic == TroubleshootingTopic.LocalNetworkPermission })

        center?.testAgain(TroubleshootingTopic.SameNetwork)
        runCurrent()
        assertEquals(true, center?.isResolved)
        model.closeTroubleshooting()
        assertNull(model.troubleshooting.value)
        runCurrent()
        assertEquals(PairingPhase.Paired, model.phase)
        assertEquals(2, model.attemptCount)
        assertEquals(listOf<TroubleshootingTopic>(TroubleshootingTopic.SameNetwork), checks.values)
    }

    @Test
    fun `Pair again in the troubleshooting center pairs again after it closes`() = runTest {
        val controller = pairingController(fixtureDevice(TVProtocol.SamsungTizen)) { attempt, _ ->
            if (attempt == 1) throw TVError.PairingRejected
        }
        val model = makeModel(controller)
        model.start()
        runCurrent()
        model.openTroubleshooting({ TroubleshootingTestResult.Failed() }, hasLocalNetworkPermission = true)
        assertEquals(
            listOf(TroubleshootingTopic.TvSettings(TVBrandFamily.Samsung), TroubleshootingTopic.PairAgain, TroubleshootingTopic.SameNetwork),
            model.troubleshooting.value?.items?.map { it.topic },
        )
        model.closeTroubleshooting(pairAgain = true)
        runCurrent()
        assertEquals(PairingPhase.Paired, model.phase)
        assertEquals(2, model.attemptCount)
    }

    @Test
    fun `closing the troubleshooting center without a passed check leaves the failure`() = runTest {
        val controller = pairingController(fixtureDevice(TVProtocol.LgWebOs)) { _, _ -> throw TVError.ConnectionRefused }
        val model = makeModel(controller)
        model.start()
        runCurrent()
        model.openTroubleshooting({ TroubleshootingTestResult.Failed(TVError.ConnectionRefused) }, hasLocalNetworkPermission = true)
        model.troubleshooting.value?.testAgain(TroubleshootingTopic.TvSettings(TVBrandFamily.Lg))
        runCurrent()
        model.closeTroubleshooting()
        runCurrent()
        assertEquals(PairingFailure.Reason.ConnectionRefused, model.phase.failure?.reason)
        assertEquals(1, model.attemptCount)
    }
}
