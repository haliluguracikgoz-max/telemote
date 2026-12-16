package app.telemote.protocols.demotv

import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.VolumeState
import java.text.Normalizer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.time.ComparableTimeMark
import kotlin.time.DurationUnit

/** What the Demo TV shows. */
sealed interface DemoScreen {
    /** The home screen with the app grid. */
    data object Home : DemoScreen

    /** An input: [DemoInput.Tv] is live TV, an HDMI port shows "no signal". */
    data class Input(val input: DemoInput) : DemoScreen

    /** An open app (Live TV opens as `Input(DemoInput.Tv)` instead). */
    data class App(val app: DemoApp) : DemoScreen
}

/**
 * The program playing in a video, music or photo app. The position moves with time while it
 * plays: read it with [position] at a time mark of the controller's time source.
 */
@ConsistentCopyVisibility
data class DemoPlayback internal constructor(
    /** Length in seconds. */
    val duration: Double,
    /** Position in seconds at [anchor]. */
    val positionAtAnchor: Double,
    /** 0 paused, 1 playing, 2, 4 or 8 fast-forward, -2, -4 or -8 rewind. */
    val rate: Double,
    /** When [positionAtAnchor] was measured. */
    val anchor: ComparableTimeMark,
) {
    internal constructor(program: DemoProgram, at: ComparableTimeMark) :
        this(duration = program.duration, positionAtAnchor = program.start, rate = 1.0, anchor = at)

    val isPaused: Boolean get() = rate == 0.0

    /** The position at [at], between 0 and [duration]. */
    fun position(at: ComparableTimeMark): Double {
        val elapsed = max(0.0, (at - anchor).toDouble(DurationUnit.SECONDS))
        return (positionAtAnchor + rate * elapsed).coerceIn(0.0, duration)
    }

    /** The photo shown at [at], from 0 (slideshows only). */
    fun slide(at: ComparableTimeMark): Int = (position(at) / SLIDE_LENGTH).toInt()

    /**
     * Fixes the position at [at] before a change. Playback stops at the end, and rewinding past
     * the start plays from the start.
     */
    internal fun settled(at: ComparableTimeMark): DemoPlayback {
        val position = position(at)
        val newRate = when {
            rate > 0 && position >= duration -> 0.0
            rate < 0 && position <= 0 -> 1.0
            else -> rate
        }
        return copy(positionAtAnchor = position, rate = newRate, anchor = at)
    }

    internal fun withRate(newRate: Double, at: ComparableTimeMark): DemoPlayback =
        settled(at).copy(rate = newRate).restartedIfFinished()

    internal fun togglingPause(at: ComparableTimeMark): DemoPlayback {
        val settled = settled(at)
        return settled.copy(rate = if (settled.rate == 1.0) 0.0 else 1.0).restartedIfFinished()
    }

    /** Playing a program that reached its end starts it over. */
    private fun restartedIfFinished(): DemoPlayback =
        if (rate > 0 && positionAtAnchor >= duration) copy(positionAtAnchor = 0.0) else this

    /** 2x, then 4x, then 8x. */
    internal fun fastForwarding(at: ComparableTimeMark): DemoPlayback {
        val settled = settled(at)
        return settled.copy(rate = if (settled.rate >= 2) min(settled.rate * 2, MAXIMUM_RATE) else 2.0)
    }

    /** -2x, then -4x, then -8x. */
    internal fun rewinding(at: ComparableTimeMark): DemoPlayback {
        val settled = settled(at)
        return settled.copy(rate = if (settled.rate <= -2) max(settled.rate * 2, -MAXIMUM_RATE) else -2.0)
    }

    internal fun skipping(seconds: Double, at: ComparableTimeMark): DemoPlayback {
        val settled = settled(at)
        return settled.copy(positionAtAnchor = (settled.positionAtAnchor + seconds).coerceIn(0.0, duration))
    }

    /**
     * Left and right, and the skip keys: ten seconds in a video or a song, one photo in a
     * slideshow.
     */
    internal fun stepping(direction: Int, isSlideshow: Boolean, at: ComparableTimeMark): DemoPlayback =
        if (isSlideshow) movingSlide(direction, at) else skipping(direction * SKIP_LENGTH, at)

    /** Moves to the next or previous photo. */
    internal fun movingSlide(step: Int, at: ComparableTimeMark): DemoPlayback {
        val settled = settled(at)
        val count = (duration / SLIDE_LENGTH).toInt()
        val target = ((settled.positionAtAnchor / SLIDE_LENGTH).toInt() + step).coerceIn(0, max(count - 1, 0))
        return settled.copy(positionAtAnchor = target * SLIDE_LENGTH)
    }

    internal fun stopped(at: ComparableTimeMark): DemoPlayback = settled(at).copy(positionAtAnchor = 0.0, rate = 0.0)

    companion object {
        /** Seconds per photo in the slideshow. */
        const val SLIDE_LENGTH: Double = 5.0

        /** Seconds a skip or a left/right press moves in a video or a song. */
        const val SKIP_LENGTH: Double = 10.0

        private const val MAXIMUM_RATE = 8.0
    }
}

/** The quick settings panel the Menu key opens. */
data class DemoMenu(val focus: Item = Item.PictureMode) {
    enum class Item {
        PictureMode,
        Input,

        /** Turns the picture off; the sound stays and any key brings the picture back. */
        PictureOff,
    }

    internal fun movingFocus(step: Int): DemoMenu {
        val items = Item.entries
        return copy(focus = items[(focus.ordinal + step).coerceIn(0, items.size - 1)])
    }
}

/** The picture modes in the quick settings. Each one tints the virtual picture. */
enum class DemoPictureMode {
    Standard,
    Vivid,
    Cinema,
    ;

    internal fun cycled(step: Int): DemoPictureMode {
        val modes = entries
        return modes[((ordinal + step) % modes.size + modes.size) % modes.size]
    }
}

/** An on-screen display the TV shows for a moment. */
data class DemoHud(
    val kind: Kind,
    /** Grows with every display, so showing the same kind again restarts its timer. */
    val sequence: Int,
) {
    enum class Kind {
        Volume,
        Channel,
        Input,
        Playback,
    }
}

/** Everything the Demo TV shows, as a value: [DemoTvController] changes it, the app draws it. */
data class DemoTvState(
    val names: DemoTvNames,
    val isOn: Boolean = true,
    /** The picture is off but the sound plays (`Command.ScreenOff`): any key turns it back on. */
    val isPictureOff: Boolean = false,
    val screen: DemoScreen = DemoScreen.Home,
    val volume: Int = 18,
    val isMuted: Boolean = false,
    /** The live TV channel, an index into [DemoChannel.lineup]. */
    val channelIndex: Int = 0,
    val previousChannelIndex: Int? = null,
    /** Digits typed for a channel number, waiting to be tuned. */
    val enteredDigits: String = "",
    /** The focused tile on the home screen, an index into [DemoApp.entries]. */
    val homeFocus: Int = 0,
    /** The program in a video, music or photo app. */
    val playback: DemoPlayback? = null,
    val searchText: String = "",
    /** The focused search result, an index into [searchResults]. */
    val searchFocus: Int = 0,
    val menu: DemoMenu? = null,
    val pictureMode: DemoPictureMode = DemoPictureMode.Standard,
    val hud: DemoHud? = null,
    /**
     * Grows with every command the TV receives, even an ignored one: the standby light flickers,
     * as on a real TV.
     */
    val receivedCommands: Int = 0,
    /** The last command the TV received, for UI tests: `key.volumeUp`, `launchApp.movies`, `text`. */
    val lastCommand: String? = null,
) {
    /** The live TV channel. */
    val channel: DemoChannel
        get() = DemoChannel.lineup[channelIndex.coerceIn(0, DemoChannel.lineup.size - 1)]

    /** The input on screen, or null on the home screen and in apps. */
    val input: DemoInput?
        get() = (screen as? DemoScreen.Input)?.input

    /** The open app, counting live TV as the Live TV app. */
    val openApp: DemoApp?
        get() = when (val current = screen) {
            DemoScreen.Home -> null
            is DemoScreen.Input -> if (current.input == DemoInput.Tv) DemoApp.LiveTv else null
            is DemoScreen.App -> current.app
        }

    /** The search field has the focus (the phone's keyboard types into it). */
    val isTextFieldFocused: Boolean
        get() = isOn && screen == DemoScreen.App(DemoApp.Search)

    /**
     * Apps whose name contains the search text, ignoring case and accents; every app while the
     * field is empty.
     */
    val searchResults: List<DemoApp>
        get() {
            val candidates = DemoApp.entries.filter { it != DemoApp.Search }
            val query = folded(searchText.trim())
            if (query.isEmpty()) return candidates
            return candidates.filter { folded(names.name(it)).contains(query) }
        }

    /** The app identifier a real TV would report: null on the home screen and while off. */
    val foregroundAppId: String?
        get() {
            if (!isOn) return null
            return when (val current = screen) {
                DemoScreen.Home -> null
                is DemoScreen.Input -> if (current.input == DemoInput.Tv) DemoApp.LiveTv.id else current.input.id
                is DemoScreen.App -> current.app.id
            }
        }

    /**
     * The input on screen as `inputs()` lists it (`TVInput.id`), for the remote's Source list
     * (#27): null on the home screen, in apps and while off. Opening Live TV shows the TV input.
     */
    val currentInputId: String?
        get() = if (isOn) input?.id else null

    /** The snapshot the remote sees. */
    internal fun controllerState(isConnected: Boolean): ControllerState {
        if (!isConnected) return ControllerState(connection = ConnectionState.Disconnected)
        return ControllerState(
            connection = ConnectionState.Connected,
            capabilities = DemoTvController.CAPABILITIES,
            supportedKeys = DemoTvController.SUPPORTED_KEYS,
            volume = VolumeState(level = volume, isMuted = isMuted),
            foregroundAppId = foregroundAppId,
            currentInputId = currentInputId,
            isTextInputFocused = isTextFieldFocused,
        )
    }

    companion object {
        /** The loudest volume (the quietest is 0). */
        const val MAXIMUM_VOLUME: Int = 100

        /** The search field keeps at most this many characters. */
        const val MAXIMUM_SEARCH_LENGTH: Int = 60

        /** Typed channel numbers have at most this many digits. */
        internal const val MAXIMUM_DIGITS: Int = 3

        /** Columns of the home screen grid. */
        const val HOME_COLUMNS: Int = 4

        /** Lowercase without accents ("Müzik" -> "muzik"), whatever the user's language. */
        private fun folded(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFD)
                .replace(COMBINING_MARKS, "")
                .lowercase(Locale.ROOT)

        private val COMBINING_MARKS = Regex("\\p{Mn}+")
    }
}
