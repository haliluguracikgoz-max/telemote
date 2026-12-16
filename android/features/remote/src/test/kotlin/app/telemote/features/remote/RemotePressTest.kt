package app.telemote.features.remote

import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.RemoteKey
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemotePressTest {
    private val sink = RecordingSink()

    @Test
    fun aTapKeySendsWhenItsButtonFires() = runTest {
        val model = makeModel(sink)
        model.press(RemoteKey.Home, isPressed = true)
        model.activate(RemoteKey.Home)
        model.press(RemoteKey.Home, isPressed = false)
        settle()
        assertEquals(listOf(tap(RemoteKey.Home)), sink.calls)
    }

    @Test
    fun aRepeatingKeyIsHeldWhileTheFingerIsDown() = runTest {
        val model = makeModel(sink)
        model.press(RemoteKey.VolumeUp, isPressed = true)
        model.activate(RemoteKey.VolumeUp)
        model.press(RemoteKey.VolumeUp, isPressed = false)
        // The button's action may also arrive after the finger lifts.
        model.press(RemoteKey.Down, isPressed = true)
        model.press(RemoteKey.Down, isPressed = false)
        model.activate(RemoteKey.Down)
        settle()
        assertEquals(
            listOf(hold(RemoteKey.VolumeUp), release(RemoteKey.VolumeUp), hold(RemoteKey.Down), release(RemoteKey.Down)),
            sink.calls,
        )
    }

    @Test
    fun talkBackActivationTapsOnce() = runTest {
        val model = makeModel(sink)
        model.activate(RemoteKey.Up)
        model.activate(RemoteKey.Digit7)
        settle()
        assertEquals(listOf(tap(RemoteKey.Up), tap(RemoteKey.Digit7)), sink.calls)
    }

    @Test
    fun aNativeKeyHeldLongEnoughBecomesALongPress() = runTest {
        val model = makeModel(sink, holdableKeys = setOf(RemoteKey.Select))
        model.press(RemoteKey.Select, isPressed = true)
        advance(449.milliseconds)
        assertEquals(0, model.screen.longPressCount)
        advance(1.milliseconds)
        assertEquals(1, model.screen.longPressCount)
        model.press(RemoteKey.Select, isPressed = false)
        model.activate(RemoteKey.Select)
        settle()
        assertEquals(listOf(hold(RemoteKey.Select), release(RemoteKey.Select)), sink.calls)
    }

    @Test
    fun aShortPressOfANativeKeyIsATap() = runTest {
        val model = makeModel(sink, holdableKeys = setOf(RemoteKey.Select))
        model.press(RemoteKey.Select, isPressed = true)
        advance(120.milliseconds)
        model.activate(RemoteKey.Select)
        model.press(RemoteKey.Select, isPressed = false)
        advance(1.seconds)
        // The finger lifts before the button fires.
        model.press(RemoteKey.Select, isPressed = true)
        model.press(RemoteKey.Select, isPressed = false)
        model.activate(RemoteKey.Select)
        advance(1.seconds)
        assertEquals(listOf(tap(RemoteKey.Select), tap(RemoteKey.Select)), sink.calls)
        assertEquals(0, model.screen.longPressCount)
    }

    @Test
    fun slidingOffAKeyCancelsThePress() = runTest {
        val model = makeModel(sink, holdableKeys = setOf(RemoteKey.Select))
        model.press(RemoteKey.Select, isPressed = true)
        model.press(RemoteKey.Select, isPressed = false)
        model.press(RemoteKey.Home, isPressed = true)
        model.press(RemoteKey.Home, isPressed = false)
        advance(1.seconds)
        assertTrue(sink.calls.isEmpty())
        assertEquals(0, model.pressesInProgress)
    }

    @Test
    fun powerOnlyActsOnACompletedTap() = runTest {
        val model = makeModel(sink, holdableKeys = setOf(RemoteKey.Power))
        model.press(RemoteKey.Power, isPressed = true)
        advance(2.seconds)
        model.press(RemoteKey.Power, isPressed = false)
        settle()
        assertTrue(sink.calls.isEmpty())
        model.activatePowerButton()
        settle()
        assertEquals(listOf(tap(RemoteKey.Power)), sink.calls)
    }

    @Test
    fun keysTheTvLacksAreIgnored() = runTest {
        val model = makeModel(sink, keys = setOf(RemoteKey.Up, RemoteKey.Down, RemoteKey.Left, RemoteKey.Right, RemoteKey.Select))
        model.activate(RemoteKey.Red)
        model.activate(RemoteKey.VolumeUp)
        model.press(RemoteKey.ChannelUp, isPressed = true)
        settle()
        assertTrue(sink.calls.isEmpty())
        assertNull(model.screen.powerButton)
    }

    @Test
    fun theBacklogIsCapped() = runTest {
        val model = makeModel(sink)
        repeat(20) { model.activate(RemoteKey.Digit1) }
        settle()
        assertEquals(RemoteTiming().maximumBacklog, sink.calls.size)
    }

    @Test
    fun losingTheTvReleasesHeldKeys() = runTest {
        val model = makeModel(sink)
        model.press(RemoteKey.Up, isPressed = true)
        model.apply(ControllerState(connection = ConnectionState.Asleep))
        model.press(RemoteKey.Up, isPressed = false)
        settle()
        assertEquals(listOf(hold(RemoteKey.Up), release(RemoteKey.Up)), sink.calls)
    }

    @Test
    fun releaseAllEndsEveryHold() = runTest {
        val model = makeModel(sink, holdableKeys = setOf(RemoteKey.Select))
        model.press(RemoteKey.VolumeDown, isPressed = true)
        model.press(RemoteKey.Select, isPressed = true)
        advance(1.seconds)
        model.releaseAll()
        model.press(RemoteKey.VolumeDown, isPressed = false)
        model.press(RemoteKey.Select, isPressed = false)
        settle()
        val calls = sink.calls
        assertEquals(4, calls.size)
        assertEquals(
            setOf(hold(RemoteKey.VolumeDown), release(RemoteKey.VolumeDown), hold(RemoteKey.Select), release(RemoteKey.Select)),
            calls.toSet(),
        )
    }

    /** A press reaches the sink in the same pass as the tap that sent it: no timer stands in between. */
    @Test
    fun aTapReachesTheSinkWithoutWaiting() = runTest {
        val model = makeModel(sink)
        val start = testScheduler.currentTime
        model.activate(RemoteKey.Home)
        settle()
        assertEquals(listOf(tap(RemoteKey.Home)), sink.calls)
        assertEquals(start, testScheduler.currentTime)
    }
}
