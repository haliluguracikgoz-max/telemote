package app.telemote.features.remote

import app.telemote.core.Command
import app.telemote.core.CommandEngine
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.SessionManager
import app.telemote.core.TVController
import app.telemote.core.TVError
import app.telemote.core.TVInput
import app.telemote.core.testing.FakeFactory
import app.telemote.core.testing.FakeKillSwitches
import app.telemote.core.testing.FakeTVController
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class EngineCommandSinkTest {
    /** A connected TV that lists one input. */
    private class InputTv(val fake: FakeTVController = FakeTVController(Fixtures.device, initialState = FakeTVController.CONNECTED)) :
        TVController by fake {
        override suspend fun inputs(): List<TVInput> = listOf(TVInput(id = "hdmi1", name = "HDMI 1"))
    }

    private fun TestScope.engine(tv: TVController) = CommandEngine(tv, backgroundScope, testScheduler.timeSource)

    private suspend fun assertFailsWith(expected: TVError, call: suspend () -> Unit) {
        try {
            call()
            fail("Expected $expected")
        } catch (error: TVError) {
            assertEquals(expected, error)
        }
    }

    @Test
    fun pressesReachTheTvInOrder() = runTest {
        val tv = InputTv()
        val sink = EngineCommandSink(engine(tv))
        sink.tap(RemoteKey.Home)
        // OK neither repeats nor is held natively by this TV: holding it is one tap.
        sink.hold(RemoteKey.Select)
        sink.release(RemoteKey.Select)
        assertEquals(listOf(Command.Key(RemoteKey.Home, KeyAction.Tap), Command.Key(RemoteKey.Select, KeyAction.Tap)), tv.fake.performed)
        assertFailsWith(TVError.Unsupported) { sink.wake() }
        assertFailsWith(TVError.Unsupported) { sink.reconnect() }
    }

    @Test
    fun theSinkAsksTheTvForItsInputsAndSwitchesThroughTheEngine() = runTest {
        val tv = InputTv()
        val sink = EngineCommandSink(engine(tv), controller = tv)
        assertEquals(listOf(TVInput(id = "hdmi1", name = "HDMI 1")), sink.inputs())
        sink.switchInput("hdmi1")
        assertEquals(listOf(Command.SwitchInput("hdmi1")), tv.fake.performed)
    }

    @Test
    fun withoutItsTvTheSinkCannotListInputs() = runTest {
        val sink = EngineCommandSink(engine(InputTv()))
        assertFailsWith(TVError.Unsupported) { sink.inputs() }
    }

    @Test
    fun aFailureThatIsNotATvErrorIsUnexpected() = runTest {
        val tv = object : TVController by InputTv() {
            override suspend fun inputs(): List<TVInput> = throw IllegalStateException("broken")
        }
        val sink = EngineCommandSink(engine(tv), controller = tv)
        assertFailsWith(TVError.ProtocolViolation("Unexpected error")) { sink.inputs() }
    }
}

class SessionCommandSinkTest {
    private suspend fun TestScope.connectedSession(): Pair<SessionManager, FakeTVController> {
        val fake = FakeTVController(Fixtures.device)
        val factory = FakeFactory().apply { register(fake) }
        val manager = SessionManager(factory, FakeKillSwitches(), backgroundScope, timeSource = testScheduler.timeSource)
        manager.connect(Fixtures.device)
        return manager to fake
    }

    @Test
    fun pressesAndInputSwitchesGoThroughTheSession() = runTest {
        val (session, tv) = connectedSession()
        val sink = SessionCommandSink(session)
        sink.tap(RemoteKey.Home)
        sink.hold(RemoteKey.Select)
        sink.release(RemoteKey.Select)
        sink.switchInput("hdmi1")
        assertEquals(
            listOf(Command.Key(RemoteKey.Home, KeyAction.Tap), Command.Key(RemoteKey.Select, KeyAction.Tap), Command.SwitchInput("hdmi1")),
            tv.performed,
        )
    }

    @Test
    fun theSessionsErrorsReachTheScreen() = runTest {
        val (session, tv) = connectedSession()
        val sink = SessionCommandSink(session)
        // This TV cannot list its inputs.
        try {
            sink.inputs()
            fail("Expected TVError.Unsupported")
        } catch (error: TVError) {
            assertEquals(TVError.Unsupported, error)
        }
        tv.failPerform(TVError.Unreachable)
        try {
            sink.tap(RemoteKey.Home)
            fail("Expected TVError.Unreachable")
        } catch (error: TVError) {
            assertEquals(TVError.Unreachable, error)
        }
    }
}
