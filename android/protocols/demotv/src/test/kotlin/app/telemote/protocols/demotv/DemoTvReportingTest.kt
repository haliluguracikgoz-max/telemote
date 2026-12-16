package app.telemote.protocols.demotv

import app.telemote.core.Command
import app.telemote.core.ConnectionState
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DemoTvReportingTest {
    @Test
    fun remembersTheLastCommandWithoutTheTypedText() {
        val tv = makeTv()
        assertNull(tv.state.lastCommand)
        tv.send(RemoteKey.VolumeUp)
        assertEquals("key.volumeUp", tv.state.lastCommand)
        tv.perform(Command.LaunchApp(DemoApp.Search.id))
        assertEquals("launchApp.search", tv.state.lastCommand)
        tv.perform(Command.Text("living room"))
        assertEquals("text", tv.state.lastCommand)
    }

    @Test
    fun namesEveryCommand() {
        val names = listOf(
            Command.Key(RemoteKey.ChannelUp, KeyAction.Down) to "key.channelUp",
            Command.SetVolume(30) to "setVolume.30",
            Command.SetMute(true) to "setMute.true",
            Command.SwitchInput("hdmi1") to "switchInput.hdmi1",
            Command.OpenChannel("news") to "openChannel.news",
            Command.DeleteBackward(2) to "deleteBackward",
            Command.SubmitText to "submitText",
            Command.PowerOff to "powerOff",
            Command.PointerClick to "pointerClick",
        )
        for ((command, name) in names) {
            assertEquals(name, command.demoName)
        }
    }

    @Test
    fun keysAreNamedAsTheyAreSerialized() {
        assertEquals("key.digit0", Command.Key(RemoteKey.Digit0).demoName)
        assertEquals("key.playPause", Command.Key(RemoteKey.PlayPause).demoName)
        assertEquals("key.previousChannel", Command.Key(RemoteKey.PreviousChannel).demoName)
    }

    @Test
    fun anIgnoredCommandIsStillTheLastOne() {
        val tv = makeTv()
        tv.send(RemoteKey.Power)
        tv.send(RemoteKey.Home)
        assertFalse(tv.state.isOn)
        assertEquals("key.home", tv.state.lastCommand)
    }

    @Test
    fun aCancelledConnectThrowsAndStaysDisconnected() = runTest {
        val controller = makeController()
        var thrown: Throwable? = null
        val caller = launch {
            currentCoroutineContext().job.cancel()
            try {
                controller.connect(pairing = null)
            } catch (error: Throwable) {
                thrown = error
                throw error
            }
        }
        caller.join()
        assertTrue(caller.isCancelled)
        // A cancelled caller gets CancellationException, never TVError.Cancelled.
        assertIs<CancellationException>(thrown)
        assertEquals(ConnectionState.Disconnected, controller.state.value.connection)
        assertFailsWith<TVError.Unreachable> { controller.perform(Command.Key(RemoteKey.Home)) }
    }
}
