package app.telemote.protocols.demotv

import app.telemote.core.Command
import app.telemote.core.RemoteKey
import app.telemote.protocols.demotv.Fixtures.at
import kotlin.test.assertNotNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DemoTvAppsTest {
    @Test
    fun aVideoFollowsTheTransportKeys() {
        val tv = makeTv()
        tv.perform(Command.LaunchApp("movies"), at(0))
        val start = assertNotNull(tv.state.playback)
        assertEquals(1_460.0, start.position(at(10)))
        tv.send(RemoteKey.Pause, at = at(10))
        assertEquals(true, tv.state.playback?.isPaused)
        assertEquals(1_460.0, tv.state.playback?.position(at(100)))
        assertEquals(DemoHud.Kind.Playback, tv.state.hud?.kind)
        tv.send(RemoteKey.PlayPause, at = at(100))
        tv.send(RemoteKey.FastForward, at = at(110))
        assertEquals(2.0, tv.state.playback?.rate)
        tv.send(RemoteKey.FastForward, RemoteKey.FastForward, RemoteKey.FastForward, at = at(110))
        assertEquals(8.0, tv.state.playback?.rate)
        tv.send(RemoteKey.Rewind, at = at(110))
        assertEquals(-2.0, tv.state.playback?.rate)
        assertEquals(1_450.0, tv.state.playback?.position(at(120)))
        tv.send(RemoteKey.Play, RemoteKey.SkipForward, at = at(120))
        assertEquals(1_460.0, tv.state.playback?.position(at(120)))
        tv.send(RemoteKey.Left, RemoteKey.Left, at = at(120))
        assertEquals(1_440.0, tv.state.playback?.position(at(120)))
        tv.send(RemoteKey.Stop, at = at(120))
        assertEquals(0.0, tv.state.playback?.position(at(500)))
        tv.send(RemoteKey.Select, at = at(500))
        assertEquals(30.0, tv.state.playback?.position(at(530)))
    }

    @Test
    fun playingAFinishedSongStartsItOver() {
        val tv = makeTv()
        tv.perform(Command.LaunchApp("music"), at(0))
        assertEquals(228.0, tv.state.playback?.position(at(1_000)))
        tv.send(RemoteKey.PlayPause, at = at(1_000))
        assertEquals(1.0, tv.state.playback?.rate)
        assertEquals(10.0, tv.state.playback?.position(at(1_010)))
    }

    @Test
    fun rewindingPastTheStartPlaysFromTheStart() {
        val tv = makeTv()
        tv.perform(Command.LaunchApp("kids"), at(0))
        tv.send(RemoteKey.Rewind, RemoteKey.Rewind, RemoteKey.Rewind, at = at(0))
        assertEquals(0.0, tv.state.playback?.position(at(100)))
        tv.send(RemoteKey.Info, at = at(100))
        assertEquals(1.0, tv.state.playback?.rate)
    }

    @Test
    fun aSlideshowStepsOnePhotoAtATime() {
        val tv = makeTv()
        tv.perform(Command.LaunchApp("photos"), at(0))
        assertEquals(2, tv.state.playback?.slide(at(12)))
        tv.send(RemoteKey.Right, at = at(12))
        assertEquals(3, tv.state.playback?.slide(at(12)))
        tv.send(RemoteKey.Left, RemoteKey.Left, RemoteKey.Left, RemoteKey.Left, RemoteKey.Left, at = at(12))
        assertEquals(0, tv.state.playback?.slide(at(12)))
        tv.send(RemoteKey.Pause, at = at(12))
        assertEquals(0, tv.state.playback?.slide(at(60)))
    }

    @Test
    fun searchTypesFromThePhoneAndOpensResults() {
        val tv = makeTv()
        tv.perform(Command.Text("ignored"))
        tv.send(RemoteKey.Search)
        assertEquals(DemoScreen.App(DemoApp.Search), tv.state.screen)
        assertTrue(tv.state.searchText.isEmpty())
        assertTrue(tv.state.controllerState(isConnected = true).isTextInputFocused)
        assertEquals(DemoApp.entries.size - 1, tv.state.searchResults.size)
        tv.perform(Command.Text("muz"))
        assertEquals(listOf(DemoApp.Music), tv.state.searchResults)
        tv.perform(Command.Text("zzz"))
        assertTrue(tv.state.searchResults.isEmpty())
        tv.perform(Command.SubmitText)
        assertEquals(DemoScreen.App(DemoApp.Search), tv.state.screen)
        tv.perform(Command.DeleteBackward(3))
        assertEquals("muz", tv.state.searchText)
        tv.perform(Command.SubmitText)
        assertEquals(DemoScreen.App(DemoApp.Music), tv.state.screen)
        assertFalse(tv.state.controllerState(isConnected = true).isTextInputFocused)
    }

    @Test
    fun searchResultsTakeTheFocus() {
        val tv = makeTv()
        tv.perform(Command.LaunchApp("search"))
        tv.send(RemoteKey.Right, RemoteKey.Right)
        assertEquals(2, tv.state.searchFocus)
        tv.perform(Command.Text("s"))
        assertEquals(0, tv.state.searchFocus)
        tv.perform(Command.DeleteBackward(10))
        tv.send(RemoteKey.Right, RemoteKey.Right, RemoteKey.Select)
        assertEquals(DemoScreen.App(DemoApp.Series), tv.state.screen)
    }

    @Test
    fun theSearchFieldKeepsOneLineOfLimitedLength() {
        val tv = makeTv()
        tv.send(RemoteKey.Search)
        tv.perform(Command.Text("a\nb"))
        assertEquals("ab", tv.state.searchText)
        tv.perform(Command.Text("x".repeat(100)))
        assertEquals(DemoTvState.MAXIMUM_SEARCH_LENGTH, tv.state.searchText.length)
    }

    @Test
    fun theSearchFieldCountsCharactersAsPeopleSeeThem() {
        val tv = makeTv()
        tv.send(RemoteKey.Search)
        // A family emoji is one character made of seven UTF-16 units; deleting one removes it whole.
        val family = "👨‍👩‍👧"
        tv.perform(Command.Text("ok$family"))
        tv.perform(Command.DeleteBackward(1))
        assertEquals("ok", tv.state.searchText)
        tv.perform(Command.Text("é"))
        tv.perform(Command.DeleteBackward(1))
        assertEquals("ok", tv.state.searchText)
    }

    @Test
    fun searchIgnoresCaseAndAccents() {
        val tv = makeTv()
        tv.send(RemoteKey.Search)
        tv.perform(Command.Text("MÜZ"))
        assertEquals(listOf(DemoApp.Music), tv.state.searchResults)
    }

    @Test
    fun liveTvOpensAsTheTuner() {
        val tv = makeTv()
        tv.perform(Command.LaunchApp("livetv"))
        assertEquals(DemoScreen.Input(DemoInput.Tv), tv.state.screen)
        assertEquals(DemoApp.LiveTv, tv.state.openApp)
        assertEquals(0, tv.state.homeFocus)
    }
}
