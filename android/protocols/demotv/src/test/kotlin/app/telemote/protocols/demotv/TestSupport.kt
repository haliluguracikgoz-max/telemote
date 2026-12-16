package app.telemote.protocols.demotv

import app.telemote.core.Command
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlinx.coroutines.test.TestScope

internal object Fixtures {
    /** A fixed time for playback positions. */
    val start: ComparableTimeMark = TestTimeSource().markNow()

    /**
     * Names as the app would pass them. Music has an accent to test accent-insensitive search; most
     * genres are left out to test the fallback to the identifier.
     */
    val names = DemoTvNames(
        apps = mapOf(
            DemoApp.LiveTv to "Live TV",
            DemoApp.Movies to "Movies",
            DemoApp.Series to "Series",
            DemoApp.Sports to "Sports",
            DemoApp.Music to "Müzik",
            DemoApp.Kids to "Kids",
            DemoApp.Photos to "Photos",
            DemoApp.Search to "Search",
        ),
        genres = mapOf(DemoGenre.News to "News"),
        inputs = mapOf(
            DemoInput.Tv to "Live TV",
            DemoInput.Hdmi1 to "HDMI 1",
            DemoInput.Hdmi2 to "HDMI 2",
            DemoInput.Hdmi3 to "HDMI 3",
        ),
    )

    /** [seconds] after [start]. */
    fun at(seconds: Int): ComparableTimeMark = start + seconds.seconds
}

/** A Demo TV as it starts: on, at home. */
internal fun makeTv(): DemoTvMachine = DemoTvMachine(DemoTvState(Fixtures.names))

/** Sends key taps, one after another. */
internal fun DemoTvMachine.send(vararg keys: RemoteKey, at: ComparableTimeMark = Fixtures.start) {
    for (key in keys) perform(Command.Key(key), at)
}

internal fun DemoTvMachine.perform(command: Command) = perform(command, Fixtures.start)

/** The error a command throws on a copy of this TV, or null when it succeeds. */
internal fun DemoTvMachine.errorFrom(command: Command): TVError? {
    val copy = DemoTvMachine(state)
    return try {
        copy.perform(command, Fixtures.start)
        null
    } catch (error: TVError) {
        error
    }
}

/** A Demo TV controller on the test's virtual time. */
internal fun TestScope.makeController(names: DemoTvNames = Fixtures.names): DemoTvController =
    DemoTvController(
        device = DemoTvController.makeDevice("Demo TV"),
        names = names,
        scope = backgroundScope,
        timeSource = testScheduler.timeSource,
    )
