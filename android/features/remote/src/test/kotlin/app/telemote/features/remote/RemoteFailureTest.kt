package app.telemote.features.remote

import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.core.TVProtocol
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteFailureTest {
    private val sink = RecordingSink()

    @Test
    fun aFailedPressShowsAToastAndDropsTheQueuedPresses() = runTest {
        sink.fail(tap(RemoteKey.Up), TVError.Unreachable)
        val model = makeModel(sink)
        model.activate(RemoteKey.Up)
        model.activate(RemoteKey.Down)
        model.press(RemoteKey.VolumeUp, isPressed = true)
        model.press(RemoteKey.VolumeUp, isPressed = false)
        settle()
        assertEquals(listOf(tap(RemoteKey.Up), release(RemoteKey.VolumeUp)), sink.calls)
        assertEquals(1, model.screen.failureCount)
        assertEquals(RemoteIssue.Unreachable, model.screen.toast?.issue)
        assertEquals(RemoteIssueAction.Troubleshoot, model.screen.toast?.action)
    }

    @Test
    fun anUnsupportedKeyKeepsTheQueue() = runTest {
        sink.fail(tap(RemoteKey.Menu), TVError.Unsupported)
        val model = makeModel(sink)
        model.activate(RemoteKey.Menu)
        model.activate(RemoteKey.Home)
        settle()
        assertEquals(listOf(tap(RemoteKey.Menu), tap(RemoteKey.Home)), sink.calls)
        assertEquals(RemoteIssue.Unsupported, model.screen.toast?.issue)
        assertNull(model.screen.toast?.action)
    }

    @Test
    fun toastsDismissThemselves() = runTest {
        sink.fail(tap(RemoteKey.Menu), TVError.Unsupported)
        sink.fail(tap(RemoteKey.Home), TVError.TimedOut)
        val model = makeModel(sink)
        model.activate(RemoteKey.Menu)
        settle()
        advance(3_900.milliseconds)
        assertNotNull(model.screen.toast)
        advance(100.milliseconds)
        assertNull(model.screen.toast)
        // A toast with a button stays longer.
        model.activate(RemoteKey.Home)
        settle()
        advance(6.seconds)
        assertEquals(RemoteIssue.Unreachable, model.screen.toast?.issue)
        advance(1.seconds)
        assertNull(model.screen.toast)
    }

    @Test
    fun theSameIssueKeepsItsToast() = runTest {
        sink.fail(tap(RemoteKey.Up), TVError.Unreachable)
        sink.fail(tap(RemoteKey.Down), TVError.TimedOut)
        val model = makeModel(sink)
        model.activate(RemoteKey.Up)
        settle()
        val first = model.screen.toast?.id
        model.activate(RemoteKey.Down)
        settle()
        assertNotNull(first)
        assertEquals(first, model.screen.toast?.id)
        assertEquals(2, model.screen.failureCount)
    }

    @Test
    fun talkBackKeepsToastsUntilDismissed() = runTest {
        sink.fail(tap(RemoteKey.Menu), TVError.Unsupported)
        val model = makeModel(sink)
        model.setKeepsToastsVisible(true)
        model.activate(RemoteKey.Menu)
        settle()
        advance(60.seconds)
        assertNotNull(model.screen.toast)
        model.dismissToast()
        assertNull(model.screen.toast)
    }

    @Test
    fun toastButtonsRoute() = runTest {
        sink.fail(tap(RemoteKey.Up), TVError.Unreachable)
        sink.fail(tap(RemoteKey.Down), TVError.Unauthorized)
        val model = makeModel(sink)
        val recorder = RouteRecorder().also { it.attach(model) }
        model.activate(RemoteKey.Up)
        settle()
        model.performToastAction()
        assertNull(model.screen.toast)
        model.activate(RemoteKey.Down)
        settle()
        model.performToastAction()
        assertEquals(
            listOf(
                RemoteRoute.Troubleshooting(TVProtocol.RokuEcp, TVError.Unreachable),
                RemoteRoute.PairAgain(Fixtures.device.id),
            ),
            recorder.routes,
        )
    }

    @Test
    fun reconnectingClearsAnUnreachableToast() = runTest {
        sink.fail(tap(RemoteKey.Up), TVError.Unreachable)
        val model = makeModel(sink)
        model.activate(RemoteKey.Up)
        settle()
        model.apply(ControllerState(connection = ConnectionState.Reconnecting(attempt = 1)))
        assertNotNull(model.screen.toast)
        model.apply(ControllerState(connection = ConnectionState.Connected))
        assertNull(model.screen.toast)
    }

    /** A sink that gives a command up (a cancellation that is not the screen's own) shows nothing. */
    @Test
    fun aCommandTheSessionGaveUpShowsNoToast() = runTest {
        val model = RemoteViewModel(
            device = Fixtures.device,
            controller = ControllerState(connection = ConnectionState.Connected, supportedKeys = Fixtures.typicalKeys),
            sink = object : RemoteCommandSink by sink {
                override suspend fun tap(key: RemoteKey) {
                    sink.tap(key)
                    if (key == RemoteKey.Home) throw CancellationException("given up")
                }
            },
            scope = backgroundScope,
        )
        model.activate(RemoteKey.Home)
        model.activate(RemoteKey.Back)
        settle()
        assertEquals(listOf(tap(RemoteKey.Home), tap(RemoteKey.Back)), sink.calls)
        assertNull(model.screen.toast)
        assertEquals(0, model.screen.failureCount)
    }
}
