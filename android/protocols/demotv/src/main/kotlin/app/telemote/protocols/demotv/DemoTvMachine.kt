package app.telemote.protocols.demotv

import app.telemote.core.Command
import app.telemote.core.KeyAction
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import java.text.BreakIterator
import kotlin.math.max
import kotlin.math.min
import kotlin.time.ComparableTimeMark

/**
 * Changes a [DemoTvState] the way a TV reacts to its remote: standby first, then a turned-off
 * picture, then keys that work everywhere, then the open menu, then the screen. Not thread-safe:
 * [DemoTvController] uses it under its lock.
 */
internal class DemoTvMachine(var state: DemoTvState) {
    private var hudCount = 0

    /**
     * Applies one command, as a TV would. A TV in standby ignores everything but power. Throws
     * [TVError.Unsupported] for the pointer, and for an app, input or channel the Demo TV does not
     * have; the command still counts as received.
     */
    fun perform(command: Command, at: ComparableTimeMark) {
        state = state.copy(receivedCommands = state.receivedCommands + 1, lastCommand = command.demoName)
        when (command) {
            // Keys arrive as taps: the Demo TV has no native press-and-hold.
            is Command.Key -> if (command.action != KeyAction.Up) press(command.key, at)
            is Command.Text -> insertText(command.text)
            is Command.DeleteBackward -> deleteBackward(command.count)
            Command.SubmitText -> submitSearch(at)
            is Command.SetVolume -> setVolume(command.level)
            is Command.SetMute -> setMute(command.muted)
            is Command.LaunchApp -> openApp(command.id, at)
            is Command.SwitchInput -> switchInput(command.id)
            is Command.OpenChannel -> tune(command.id)
            Command.PowerOn -> turnOn()
            Command.PowerOff -> turnOff()
            Command.ScreenOff -> turnPictureOff()
            is Command.PointerMove, Command.PointerClick, is Command.PointerScroll -> throw TVError.Unsupported
        }
    }

    /** Hides the display, unless a newer one replaced it. */
    fun hideHud(sequence: Int) {
        if (state.hud?.sequence == sequence) state = state.copy(hud = null)
    }

    /** Tunes the typed number, if a channel has it, and clears the digits either way. */
    fun commitDigits() {
        val typed = state.enteredDigits
        state = state.copy(enteredDigits = "")
        val number = typed.toIntOrNull() ?: return
        val index = DemoChannel.lineup.indexOfFirst { it.number == number }
        if (index >= 0) tune(index)
    }

    // Keys

    fun press(key: RemoteKey, at: ComparableTimeMark) {
        if (!state.isOn) {
            if (key == RemoteKey.Power || key == RemoteKey.PowerOn) turnOn()
            return
        }
        if (state.isPictureOff && key !in KEEPS_PICTURE_OFF) {
            // The key only brings the picture back.
            state = state.copy(isPictureOff = false)
            return
        }
        if (pressAnywhere(key, at) || pressWhileTypingDigits(key)) return
        if (state.menu != null && pressInMenu(key)) return
        when (val screen = state.screen) {
            DemoScreen.Home -> pressOnHome(key, at)
            is DemoScreen.Input -> pressOnInput(screen.input, key)
            is DemoScreen.App -> pressInApp(screen.app, key, at)
        }
    }

    /** Keys that act the same on every screen. Returns false for the others. */
    private fun pressAnywhere(key: RemoteKey, at: ComparableTimeMark): Boolean {
        val digit = key.digitValue
        if (digit != null) {
            enterDigit(digit)
            return true
        }
        when (key) {
            RemoteKey.Power, RemoteKey.PowerOff -> turnOff()
            RemoteKey.PowerOn -> Unit
            RemoteKey.VolumeUp -> changeVolume(1)
            RemoteKey.VolumeDown -> changeVolume(-1)
            RemoteKey.Mute -> setMute(!state.isMuted)
            RemoteKey.ChannelUp -> changeChannel(1)
            RemoteKey.ChannelDown -> changeChannel(-1)
            RemoteKey.PreviousChannel -> goToPreviousChannel()
            RemoteKey.Home -> goHome()
            RemoteKey.Menu -> state = state.copy(menu = if (state.menu == null) DemoMenu() else null)
            RemoteKey.Input -> cycleInput()
            RemoteKey.Search -> open(DemoApp.Search, at)
            RemoteKey.Exit -> exitToLiveTv()
            else -> return false
        }
        return true
    }

    /** While digits are typed, OK tunes them at once and Back forgets them. */
    private fun pressWhileTypingDigits(key: RemoteKey): Boolean {
        if (state.enteredDigits.isEmpty()) return false
        when (key) {
            RemoteKey.Select -> commitDigits()
            RemoteKey.Back -> state = state.copy(enteredDigits = "")
            else -> return false
        }
        return true
    }

    /** Exit closes the menu, or leaves the home screen and apps for live TV. */
    private fun exitToLiveTv() {
        if (state.menu != null) {
            state = state.copy(menu = null)
        } else if (state.input != DemoInput.Tv) {
            switchInput(DemoInput.Tv)
        }
    }

    /** Returns false when the key closed the menu and should act on the screen too. */
    private fun pressInMenu(key: RemoteKey): Boolean {
        var current = state.menu ?: return false
        when (key) {
            RemoteKey.Up -> current = current.movingFocus(-1)
            RemoteKey.Down -> current = current.movingFocus(1)
            RemoteKey.Left, RemoteKey.Right ->
                if (current.focus == DemoMenu.Item.PictureMode) {
                    state = state.copy(pictureMode = state.pictureMode.cycled(if (key == RemoteKey.Right) 1 else -1))
                }
            RemoteKey.Select -> {
                activate(current.focus)
                return true
            }
            RemoteKey.Back -> {
                state = state.copy(menu = null)
                return true
            }
            else -> {
                state = state.copy(menu = null)
                return false
            }
        }
        state = state.copy(menu = current)
        return true
    }

    private fun activate(item: DemoMenu.Item) {
        when (item) {
            DemoMenu.Item.PictureMode -> state = state.copy(pictureMode = state.pictureMode.cycled(1))
            DemoMenu.Item.Input -> cycleInput()
            DemoMenu.Item.PictureOff -> state = state.copy(menu = null, isPictureOff = true)
        }
    }

    private fun pressOnHome(key: RemoteKey, at: ComparableTimeMark) {
        when (key) {
            RemoteKey.Left -> moveHomeFocus(rows = 0, columns = -1)
            RemoteKey.Right -> moveHomeFocus(rows = 0, columns = 1)
            RemoteKey.Up -> moveHomeFocus(rows = -1, columns = 0)
            RemoteKey.Down -> moveHomeFocus(rows = 1, columns = 0)
            RemoteKey.Select -> DemoApp.entries.getOrNull(state.homeFocus)?.let { open(it, at) }
            else -> Unit
        }
    }

    /** Moves the focus on the grid, stopping at its edges. */
    private fun moveHomeFocus(rows: Int, columns: Int) {
        val width = DemoTvState.HOME_COLUMNS
        val count = DemoApp.entries.size
        val height = (count + width - 1) / width
        val row = (state.homeFocus / width + rows).coerceIn(0, height - 1)
        val column = (state.homeFocus % width + columns).coerceIn(0, width - 1)
        state = state.copy(homeFocus = min(row * width + column, count - 1))
    }

    /** Live TV and the HDMI inputs. Up and down change the channel on live TV. */
    private fun pressOnInput(input: DemoInput, key: RemoteKey) {
        val banner = if (input == DemoInput.Tv) DemoHud.Kind.Channel else DemoHud.Kind.Input
        when {
            key == RemoteKey.Back -> goHome()
            key == RemoteKey.Select || key == RemoteKey.Info -> showHud(banner)
            key == RemoteKey.Up && input == DemoInput.Tv -> changeChannel(1)
            key == RemoteKey.Down && input == DemoInput.Tv -> changeChannel(-1)
        }
    }

    private fun pressInApp(app: DemoApp, key: RemoteKey, at: ComparableTimeMark) {
        when {
            key == RemoteKey.Back -> goHome()
            app.content == DemoApp.Content.Search -> pressInSearch(key, at)
            else -> pressInPlayer(key, isSlideshow = app.content == DemoApp.Content.Slideshow, at = at)
        }
    }

    /** Left and right move along the results; OK opens one. */
    private fun pressInSearch(key: RemoteKey, at: ComparableTimeMark) {
        when (key) {
            RemoteKey.Left -> state = state.copy(searchFocus = max(state.searchFocus - 1, 0))
            RemoteKey.Right ->
                state = state.copy(searchFocus = min(state.searchFocus + 1, max(state.searchResults.size - 1, 0)))
            RemoteKey.Select -> submitSearch(at)
            else -> Unit
        }
    }

    /** Transport keys, OK (play or pause) and left and right; up, down and Info show the controls. */
    private fun pressInPlayer(key: RemoteKey, isSlideshow: Boolean, at: ComparableTimeMark) {
        val current = state.playback?.settled(at) ?: return
        val next = when (key) {
            RemoteKey.Select, RemoteKey.PlayPause -> current.togglingPause(at)
            RemoteKey.Play -> current.withRate(1.0, at)
            RemoteKey.Pause -> current.withRate(0.0, at)
            RemoteKey.FastForward -> current.fastForwarding(at)
            RemoteKey.Rewind -> current.rewinding(at)
            RemoteKey.Stop -> current.stopped(at)
            RemoteKey.Right, RemoteKey.SkipForward -> current.stepping(1, isSlideshow, at)
            RemoteKey.Left, RemoteKey.SkipBackward -> current.stepping(-1, isSlideshow, at)
            RemoteKey.Up, RemoteKey.Down, RemoteKey.Info -> current
            else -> return
        }
        state = state.copy(playback = next)
        showHud(DemoHud.Kind.Playback)
    }

    // Commands other than keys

    private fun openApp(id: String, at: ComparableTimeMark) {
        val app = DemoApp.of(id) ?: throw TVError.Unsupported
        if (state.isOn) open(app, at)
    }

    private fun switchInput(id: String) {
        val input = DemoInput.of(id) ?: throw TVError.Unsupported
        if (state.isOn) switchInput(input)
    }

    private fun tune(channelId: String) {
        val index = DemoChannel.lineup.indexOfFirst { it.id == channelId }
        if (index < 0) throw TVError.Unsupported
        if (state.isOn) tune(index)
    }

    /** The picture goes dark, the sound stays. */
    private fun turnPictureOff() {
        if (state.isOn) state = state.copy(menu = null, isPictureOff = true)
    }

    // Power

    private fun turnOn() {
        state = state.copy(isOn = true)
    }

    /** Standby closes apps, menus and displays; an input stays selected for the next power on. */
    private fun turnOff() {
        state = state.copy(
            isOn = false,
            isPictureOff = false,
            menu = null,
            hud = null,
            enteredDigits = "",
            playback = null,
            screen = if (state.screen is DemoScreen.App) DemoScreen.Home else state.screen,
        )
    }

    // Sound

    private fun changeVolume(step: Int) = setVolume(state.volume + step)

    /** Any volume change unmutes, as on most TVs. */
    private fun setVolume(level: Int) {
        if (!state.isOn) return
        state = state.copy(volume = level.coerceIn(0, DemoTvState.MAXIMUM_VOLUME), isMuted = false)
        showHud(DemoHud.Kind.Volume)
    }

    private fun setMute(muted: Boolean) {
        if (!state.isOn) return
        state = state.copy(isMuted = muted)
        showHud(DemoHud.Kind.Volume)
    }

    // Screens

    private fun goHome() {
        closeOverlays()
        state = state.copy(playback = null, screen = DemoScreen.Home)
    }

    /** Opens an app; the home screen focus follows it. */
    private fun open(app: DemoApp, at: ComparableTimeMark) {
        state = state.copy(homeFocus = app.ordinal)
        if (app == DemoApp.LiveTv) {
            switchInput(DemoInput.Tv)
            return
        }
        closeOverlays()
        state = state.copy(
            screen = DemoScreen.App(app),
            searchText = "",
            searchFocus = 0,
            playback = app.program?.let { DemoPlayback(it, at) },
        )
    }

    /** Switches to an input and shows its name (live TV shows the channel). */
    private fun switchInput(input: DemoInput) {
        closeOverlays()
        state = state.copy(playback = null, screen = DemoScreen.Input(input))
        showHud(if (input == DemoInput.Tv) DemoHud.Kind.Channel else DemoHud.Kind.Input)
    }

    /** The Input key: the tuner first, then each HDMI port in turn. */
    private fun cycleInput() = switchInput(state.input?.next ?: DemoInput.Tv)

    /** Closes the menu and forgets typed digits. */
    private fun closeOverlays() {
        state = state.copy(menu = null, enteredDigits = "")
    }

    private fun showHud(kind: DemoHud.Kind) {
        hudCount += 1
        state = state.copy(hud = DemoHud(kind, hudCount))
    }

    // Channels

    /** Tunes a channel on live TV, switching to it from anywhere. */
    private fun tune(index: Int) {
        if (index !in DemoChannel.lineup.indices) return
        if (index != state.channelIndex) {
            state = state.copy(previousChannelIndex = state.channelIndex, channelIndex = index)
        }
        switchInput(DemoInput.Tv)
    }

    /** Channel up and down wrap around the lineup. */
    private fun changeChannel(step: Int) {
        val count = DemoChannel.lineup.size
        tune(((state.channelIndex + step) % count + count) % count)
    }

    private fun goToPreviousChannel() {
        val previous = state.previousChannelIndex
        if (previous == null) switchInput(DemoInput.Tv) else tune(previous)
    }

    /**
     * Adds a typed digit. A number no other channel number starts with is tuned at once; otherwise
     * it waits for more digits, OK, or the digit timer.
     */
    private fun enterDigit(digit: Int) {
        state = state.copy(menu = null, enteredDigits = state.enteredDigits + digit)
        if (isDigitEntryComplete) commitDigits()
    }

    private val isDigitEntryComplete: Boolean
        get() {
            val digits = state.enteredDigits
            if (digits.length >= DemoTvState.MAXIMUM_DIGITS) return true
            // Leading zeros keep the entry open: "0" may become "05".
            val significant = digits.trimStart('0')
            if (significant.isEmpty()) return false
            return DemoChannel.lineup.none { channel ->
                val number = channel.number.toString()
                number.length > significant.length && number.startsWith(significant)
            }
        }

    // Search field

    private fun insertText(text: String) {
        if (!state.isTextFieldFocused) return
        val typed = text.filterNot { it in NEWLINES }
        val combined = (state.searchText + typed).graphemePrefix(DemoTvState.MAXIMUM_SEARCH_LENGTH)
        state = state.copy(searchText = combined, searchFocus = 0)
    }

    private fun deleteBackward(count: Int) {
        if (!state.isTextFieldFocused || count <= 0) return
        state = state.copy(searchText = state.searchText.dropLastGraphemes(count), searchFocus = 0)
    }

    /** Enter opens the focused result. */
    private fun submitSearch(at: ComparableTimeMark) {
        if (!state.isTextFieldFocused) return
        state.searchResults.getOrNull(state.searchFocus)?.let { open(it, at) }
    }

    private companion object {
        /** Sound and power keys work without bringing the picture back. */
        val KEEPS_PICTURE_OFF = setOf(
            RemoteKey.VolumeUp,
            RemoteKey.VolumeDown,
            RemoteKey.Mute,
            RemoteKey.Power,
            RemoteKey.PowerOff,
        )

        /** Line breaks a one-line field drops, as Swift's `Character.isNewline` does. */
        val NEWLINES = setOf('\n', '\r', '\u000B', '\u000C', '\u0085', ' ', ' ')
    }
}

/** The digit of a number pad key. */
internal val RemoteKey.digitValue: Int?
    get() = (0..9).firstOrNull { RemoteKey.digit(it) == this }

/** A short, stable name for UI tests ([DemoTvState.lastCommand]). Typed text stays out of it. */
internal val Command.demoName: String
    get() = when (this) {
        is Command.Key -> "key.${RemoteKey.serializer().descriptor.getElementName(key.ordinal)}"
        is Command.Text -> "text"
        is Command.DeleteBackward -> "deleteBackward"
        Command.SubmitText -> "submitText"
        is Command.SetVolume -> "setVolume.$level"
        is Command.SetMute -> "setMute.$muted"
        is Command.LaunchApp -> "launchApp.$id"
        is Command.SwitchInput -> "switchInput.$id"
        is Command.OpenChannel -> "openChannel.$id"
        Command.PowerOn -> "powerOn"
        Command.PowerOff -> "powerOff"
        Command.ScreenOff -> "screenOff"
        is Command.PointerMove -> "pointerMove"
        Command.PointerClick -> "pointerClick"
        is Command.PointerScroll -> "pointerScroll"
    }

/** The first [count] user-perceived characters (grapheme clusters), as Swift's `prefix` counts. */
internal fun String.graphemePrefix(count: Int): String {
    val boundaries = BreakIterator.getCharacterInstance()
    boundaries.setText(this)
    var end = 0
    repeat(count) {
        val next = boundaries.following(end)
        if (next == BreakIterator.DONE) return this
        end = next
    }
    return substring(0, end)
}

/** Drops the last [count] user-perceived characters, as Swift's `dropLast` counts. */
internal fun String.dropLastGraphemes(count: Int): String {
    val boundaries = BreakIterator.getCharacterInstance()
    boundaries.setText(this)
    var end = length
    repeat(count) {
        if (end == 0) return ""
        end = boundaries.preceding(end)
        if (end == BreakIterator.DONE) return ""
    }
    return substring(0, end)
}
