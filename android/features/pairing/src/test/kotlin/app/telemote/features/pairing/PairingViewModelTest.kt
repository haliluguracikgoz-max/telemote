@file:OptIn(ExperimentalCoroutinesApi::class)

package app.telemote.features.pairing

import app.cash.turbine.test
import app.telemote.core.CodeFormat
import app.telemote.core.CredentialStore
import app.telemote.core.PairingPrompt
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import app.telemote.core.testing.FakeTVController
import app.telemote.core.testing.Suspension
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingViewModelTest {
    private fun TestScope.makeModel(
        controller: FakeTVController,
        credentials: CredentialStore? = null,
        timing: PairingTiming? = null,
    ) = PairingViewModel(controller, credentials, timing, screenScope())

    // Accept on the TV

    @Test
    fun `Samsung - Allow on the TV pairs and ends connected`() = runTest {
        val tvAnswer = Suspension()
        val controller = pairingController(fixtureDevice(TVProtocol.SamsungTizen)) { _, pairing ->
            pairing.show(PairingPrompt.AcceptOnTV)
            tvAnswer.await()
            pairing.finish()
        }
        val model = makeModel(controller)
        assertEquals(PairingPhase.Idle, model.phase)
        assertEquals(TVBrandFamily.Samsung, model.brand)

        model.start()
        runCurrent()
        assertEquals(30.seconds, model.phase.countdown?.total)
        assertEquals(30, model.phase.countdown?.secondsRemaining)

        tvAnswer.resume()
        runCurrent()
        assertEquals(PairingPhase.Paired, model.phase)
        assertEquals(1, model.attemptCount)
        assertEquals(1, controller.connects.value)
        assertEquals(0, controller.disconnects.value)
    }

    @Test
    fun `the countdown ticks every second, waits a grace period, then reports an expired request`() = runTest {
        val neverAnswered = Suspension()
        val controller = pairingController(fixtureDevice(TVProtocol.LgWebOs)) { _, pairing ->
            pairing.show(PairingPrompt.AcceptOnTV)
            neverAnswered.await()
        }
        val model = makeModel(controller, timing = PairingTiming(acceptWindow = 3.seconds, acceptGrace = 2.seconds))
        model.start()
        runCurrent()
        assertNotNull(model.phase.countdown)

        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(2, model.phase.countdown?.secondsRemaining)
        assertEquals(2.0 / 3.0, model.phase.countdown?.fractionRemaining ?: 0.0, 1e-9)
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(1, model.phase.countdown?.secondsRemaining)
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(true, model.phase.countdown?.hasEnded)
        assertEquals(0, model.phase.countdown?.secondsRemaining)

        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(PairingFailure.Reason.PromptExpired, model.phase.failure?.reason)
        assertEquals(PairingAction.TryAgain, model.phase.failure?.primaryAction)
        assertEquals(1, controller.disconnects.value)
    }

    @Test
    fun `after the TV accepts, the screen shows the connection finishing`() = runTest {
        val tvAnswer = Suspension()
        val capabilities = Suspension()
        val controller = pairingController(fixtureDevice(TVProtocol.LgWebOs)) { _, pairing ->
            pairing.show(PairingPrompt.AcceptOnTV)
            tvAnswer.await()
            pairing.finish()
            capabilities.await()
        }
        val model = makeModel(controller)
        model.start()
        runCurrent()
        assertNotNull(model.phase.countdown)
        tvAnswer.resume()
        runCurrent()
        assertEquals(PairingPhase.Connecting, model.phase)
        capabilities.resume()
        runCurrent()
        assertEquals(PairingPhase.Paired, model.phase)
    }

    // Codes

    @Test
    fun `Android TV - the typed code is normalized and sent automatically when complete`() = runTest {
        val received = Recorder<String>()
        val controller = pairingController(fixtureDevice(TVProtocol.AndroidTvRemote)) { _, pairing ->
            pairing.show(PairingPrompt.EnterCode(CodeFormat.SIX_HEX))
            received.append(pairing.requestCode(CodeFormat.SIX_HEX, 1))
            pairing.finish()
        }
        val model = makeModel(controller)
        model.start()
        runCurrent()
        assertEquals(false, model.phase.codeRequest?.followsWrongCode)

        model.updateCode("a1b2c")
        assertEquals("A1B2C", model.codeEntry?.characters)
        assertNotNull(model.phase.codeRequest)
        model.updateCode("a1b2c٣")
        runCurrent()
        assertEquals(PairingPhase.Paired, model.phase)
        assertEquals(listOf("A1B2C3"), received.values)
    }

    @Test
    fun `a code pairing walks through its phases in order`() = runTest {
        val controller = pairingController(fixtureDevice(TVProtocol.AndroidTvRemote)) { _, pairing ->
            pairing.show(PairingPrompt.EnterCode(CodeFormat.SIX_HEX))
            pairing.requestCode(CodeFormat.SIX_HEX, 1)
            pairing.finish()
        }
        val model = makeModel(controller)
        model.state.map { it.phase::class }.distinctUntilChanged().test {
            assertEquals(PairingPhase.Idle::class, awaitItem())
            model.start()
            runCurrent()
            assertEquals(PairingPhase.Connecting::class, awaitItem())
            assertEquals(PairingPhase.EnteringCode::class, awaitItem())
            model.updateCode("123456")
            runCurrent()
            assertEquals(PairingPhase.CheckingCode::class, awaitItem())
            assertEquals(PairingPhase.Connecting::class, awaitItem())
            assertEquals(PairingPhase.Paired::class, awaitItem())
        }
    }

    @Test
    fun `a wrong code asks for the new one with an empty field`() = runTest {
        val received = Recorder<String>()
        val controller = pairingController(fixtureDevice(TVProtocol.AndroidTvRemote)) { _, pairing ->
            received.append(pairing.requestCode(CodeFormat.SIX_HEX, 1))
            received.append(pairing.requestCode(CodeFormat.SIX_HEX, 2))
            pairing.finish()
        }
        val model = makeModel(controller)
        model.start()
        runCurrent()
        assertEquals(1, model.phase.codeRequest?.attempt)
        model.updateCode("111111")
        runCurrent()
        assertEquals(2, model.phase.codeRequest?.attempt)
        assertEquals(true, model.phase.codeRequest?.followsWrongCode)
        assertEquals("", model.codeEntry?.characters)

        model.updateCode("ABCDEF")
        runCurrent()
        assertEquals(PairingPhase.Paired, model.phase)
        assertEquals(listOf("111111", "ABCDEF"), received.values)
    }

    @Test
    fun `a code typed before the adapter asks is kept and sent when it asks`() = runTest {
        val adapterReady = Suspension()
        val received = Recorder<String>()
        val controller = pairingController(fixtureDevice(TVProtocol.AndroidTvRemote)) { _, pairing ->
            pairing.show(PairingPrompt.EnterCode(CodeFormat.SIX_HEX))
            adapterReady.await()
            received.append(pairing.requestCode(CodeFormat.SIX_HEX, 1))
            pairing.finish()
        }
        val model = makeModel(controller)
        model.start()
        runCurrent()
        assertNotNull(model.phase.codeRequest)
        model.updateCode("c0ffee")
        assertEquals(true, model.codeEntry?.isComplete)
        assertNotNull(model.phase.codeRequest)

        adapterReady.resume()
        runCurrent()
        assertEquals(PairingPhase.Paired, model.phase)
        assertEquals(listOf("C0FFEE"), received.values)
    }

    @Test
    fun `cancel during code entry tells the adapter and closes the connection`() = runTest {
        val outcome = Recorder<String>()
        val controller = pairingController(fixtureDevice(TVProtocol.AndroidTvRemote)) { _, pairing ->
            try {
                pairing.requestCode(CodeFormat.SIX_HEX, 1)
            } catch (error: TVError) {
                outcome.append("tv: $error")
                throw error
            } catch (error: CancellationException) {
                // Kotlin cancels the adapter's coroutine too: either way it learns the request ended.
                outcome.append("cancelled")
                throw error
            }
        }
        val model = makeModel(controller)
        model.start()
        runCurrent()
        assertNotNull(model.phase.codeRequest)

        model.cancel()
        assertEquals(PairingPhase.Cancelled, model.phase)
        assertEquals(null, model.codeEntry)
        runCurrent()
        assertEquals(1, outcome.values.size)
        assertTrue(outcome.values.single() in listOf("tv: ${TVError.Cancelled}", "cancelled"))
        assertEquals(1, controller.disconnects.value)
        assertEquals(PairingPhase.Cancelled, model.phase)
    }

    @Test
    fun `a code that takes too long to check times out`() = runTest {
        val neverChecked = Suspension()
        val controller = pairingController(fixtureDevice(TVProtocol.AndroidTvRemote)) { _, pairing ->
            pairing.requestCode(CodeFormat.SIX_HEX, 1)
            neverChecked.await()
        }
        val model = makeModel(controller, timing = PairingTiming(acceptWindow = 60.seconds, codeCheckTimeout = 20.seconds))
        model.start()
        runCurrent()
        assertNotNull(model.phase.codeRequest)
        model.updateCode("123456")
        assertEquals(PairingPhase.CheckingCode, model.phase)

        advanceTimeBy(19.seconds)
        runCurrent()
        assertEquals(PairingPhase.CheckingCode, model.phase)
        advanceTimeBy(1.seconds)
        runCurrent()
        assertEquals(PairingFailure.Reason.TimedOut, model.phase.failure?.reason)
        assertFalse(model.phase.isInProgress)
    }
}
