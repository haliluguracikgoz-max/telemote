package app.telemote.features.remote

import app.telemote.core.Capability
import app.telemote.core.ConnectionState
import app.telemote.core.ControllerState
import app.telemote.core.PairingPrompt
import app.telemote.core.RemoteKey
import app.telemote.core.TVError
import app.telemote.core.TVInput
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A kind of TV, with the keys and capabilities its adapter reports, and the Source key it gets. */
data class SourceCase(
    val name: String,
    val keys: Set<RemoteKey>,
    val capabilities: Set<Capability>,
    val expected: SourceButton?,
)

private val keysWithSource = Fixtures.typicalKeys + RemoteKey.Input

/** Samsung: KEY_SOURCE, and no input list over its remote protocol. */
private val samsungLike = SourceCase(
    name = "Samsung-like TV",
    keys = keysWithSource,
    capabilities = setOf(
        Capability.Dpad, Capability.Volume, Capability.Mute, Capability.Channel, Capability.NumberPad,
        Capability.MediaTransport, Capability.Power, Capability.PowerOn,
    ),
    expected = SourceButton.Key,
)

/** LG webOS: INPUT_HUB, and the external input list. */
private val lgLike = SourceCase(
    name = "LG-like TV",
    keys = keysWithSource,
    capabilities = setOf(
        Capability.Dpad, Capability.NumberPad, Capability.MediaTransport, Capability.Channel, Capability.Pointer,
        Capability.AppList, Capability.InputList, Capability.InputSwitch,
    ),
    expected = SourceButton.InputList(hasSourceKey = true),
)

/** A Roku TV lists its inputs (tvinput.* apps) but has no Source key. */
private val rokuTvLike = SourceCase(
    name = "Roku-TV-like TV",
    keys = Fixtures.typicalKeys,
    capabilities = setOf(
        Capability.Dpad, Capability.Volume, Capability.Mute, Capability.Power, Capability.AppList,
        Capability.AppLaunch, Capability.InputList, Capability.InputSwitch,
    ),
    expected = SourceButton.InputList(hasSourceKey = false),
)

private val sourceCases = listOf(
    samsungLike,
    lgLike,
    rokuTvLike,
    // A Roku player has no inputs of its own.
    SourceCase(
        name = "Roku-player-like TV",
        keys = Fixtures.typicalKeys,
        capabilities = setOf(Capability.Dpad, Capability.MediaTransport, Capability.Keyboard, Capability.AppList, Capability.AppLaunch),
        expected = null,
    ),
    // Android TV Remote v2 cannot send TV_INPUT.
    SourceCase(
        name = "Android-TV-like TV",
        keys = Fixtures.typicalKeys,
        capabilities = setOf(Capability.Dpad, Capability.Volume, Capability.Mute, Capability.MediaTransport, Capability.AppLaunch),
        expected = null,
    ),
    SourceCase(
        name = "Demo TV",
        keys = keysWithSource,
        capabilities = setOf(
            Capability.Dpad, Capability.Volume, Capability.Mute, Capability.Channel, Capability.NumberPad,
            Capability.AppList, Capability.InputList, Capability.InputSwitch,
        ),
        expected = SourceButton.InputList(hasSourceKey = true),
    ),
    SourceCase(
        name = "TV that lists its inputs but cannot switch",
        keys = keysWithSource,
        capabilities = setOf(Capability.Dpad, Capability.InputList),
        expected = SourceButton.Key,
    ),
    SourceCase(
        name = "TV that switches inputs but cannot list them",
        keys = Fixtures.typicalKeys,
        capabilities = setOf(Capability.Dpad, Capability.InputSwitch),
        expected = null,
    ),
)

private fun TestScope.makeModel(sink: RecordingSink, tv: SourceCase, connection: ConnectionState = ConnectionState.Connected) =
    makeModel(sink, keys = tv.keys, connection = connection, capabilities = tv.capabilities)

/** #27: the Source key shows for every TV that can switch its source, and only for those. */
class RemoteSourceKeyTest {
    private val sink = RecordingSink()

    @Test
    fun eachTvGetsTheSourceKeyItCanUse() = runTest {
        for (tv in sourceCases) {
            val controls = RemoteControls(tv.keys, tv.capabilities)
            assertEquals(tv.name, tv.expected, controls.source)
            // The TV's own Source key can be pressed: from the key, or from the list's TV menu row.
            assertEquals(tv.name, RemoteKey.Input in tv.keys, controls.shows(RemoteKey.Input))
            assertEquals(tv.name, tv.expected, makeModel(sink, tv).screen.sourceButton)
        }
    }

    @Test
    fun theSavedCapabilitiesDrawTheSourceKeyUntilTheTvReportsItsOwn() = runTest {
        val device = Fixtures.device.copy(
            capabilities = setOf(Capability.Dpad, Capability.InputList, Capability.InputSwitch),
            supportedKeys = Fixtures.typicalKeys,
        )
        val model = RemoteViewModel(device, ControllerState(connection = ConnectionState.Connecting), sink, scope = backgroundScope)
        assertEquals(SourceButton.InputList(hasSourceKey = false), model.screen.sourceButton)

        // After a TV update, the TV no longer lists its inputs.
        model.apply(
            ControllerState(
                connection = ConnectionState.Connected,
                capabilities = setOf(Capability.Dpad),
                supportedKeys = Fixtures.typicalKeys,
            ),
        )
        assertNull(model.screen.sourceButton)
    }

    @Test
    fun theSourceKeyHidesWhileAPanelShows() = runTest {
        val connections = listOf(
            ConnectionState.Asleep,
            ConnectionState.Failed(TVError.Unauthorized),
            ConnectionState.Failed(TVError.TimedOut),
            ConnectionState.Pairing(PairingPrompt.AcceptOnTV),
        )
        for (connection in connections) {
            val model = makeModel(sink, lgLike, connection)
            assertNotNull("$connection", model.screen.panel)
            assertNull("$connection", model.screen.sourceButton)
            model.activateSourceButton()
            assertNull("$connection", model.screen.inputPicker)
        }
    }

    @Test
    fun aTvWithoutASourceListGetsItsSourceKeyAndTheRemoteStays() = runTest {
        val model = makeModel(sink, samsungLike)
        val routes = RouteRecorder().also { it.attach(model) }
        model.toggleNumberPad()
        model.activateSourceButton()
        // No sheet and no navigation: the user answers whatever the TV shows with the D-pad and OK, so
        // the D-pad takes the number pad's place.
        assertNull(model.screen.inputPicker)
        assertFalse(model.screen.isNumberPadShown)
        settle()
        assertEquals(listOf(tap(RemoteKey.Input)), sink.calls)
        assertTrue(routes.routes.isEmpty())
    }

    @Test
    fun aFailedSourceKeyGivesTheErrorHapticAndAToast() = runTest {
        val model = makeModel(sink, samsungLike)
        sink.fail(tap(RemoteKey.Input), TVError.Unreachable)
        model.activateSourceButton()
        settle()
        assertEquals(1, model.screen.failureCount)
        assertEquals(RemoteIssue.Unreachable, model.screen.toast?.issue)
        assertEquals(RemoteToastMessage.Issue(RemoteIssue.Unreachable), model.screen.toast?.message)
    }

    @Test
    fun aRefusedSourceKeySpeaksOfTheKeyNotOfAnInput() = runTest {
        val model = makeModel(sink, samsungLike)
        sink.fail(tap(RemoteKey.Input), TVError.Unsupported)
        model.activateSourceButton()
        settle()
        assertEquals(RemoteToastMessage.Issue(RemoteIssue.Unsupported), model.screen.toast?.message)
    }
}

/** #27: the list of the TV's inputs, from the Source key. */
class RemoteSourceListTest {
    private val sink = RecordingSink()
    private val inputs = listOf(
        TVInput(id = "tv", name = "Live TV"),
        TVInput(id = "hdmi1", name = "HDMI 1"),
        TVInput(id = "hdmi2", name = "Game Console"),
    )

    private fun TestScope.makeListModel(tv: SourceCase = lgLike): RemoteViewModel {
        sink.tvInputs = inputs
        return makeModel(sink, tv)
    }

    /** A connected LG-like TV that shows the input with [currentInputId] (null: unknown, or an app). */
    private fun showing(currentInputId: String?) = ControllerState(
        connection = ConnectionState.Connected,
        capabilities = lgLike.capabilities,
        supportedKeys = lgLike.keys,
        currentInputId = currentInputId,
    )

    /** Opens the list and waits for the TV's answer. */
    private fun TestScope.openList(model: RemoteViewModel) {
        model.activateSourceButton()
        settle()
    }

    private fun RemoteViewModel.marked(): List<TVInput> = inputs.filter { screen.isCurrent(it) }

    @Test
    fun theListShowsTheTvsInputsInItsOrder() = runTest {
        val model = makeListModel()
        model.activateSourceButton()
        assertEquals(InputPicker(InputPicker.Content.Loading, offersSourceKey = true), model.screen.inputPicker)
        settle()
        assertEquals(InputPicker(InputPicker.Content.Inputs(inputs), offersSourceKey = true), model.screen.inputPicker)
        assertEquals(listOf(RecordingSink.Call.Inputs), sink.calls)
        assertEquals(0, model.screen.failureCount)
    }

    @Test
    fun theMarkFollowsTheInputTheTvShows() = runTest {
        val model = makeListModel()
        openList(model)
        // The TV does not say which input it shows: no mark.
        assertTrue(model.marked().isEmpty())

        model.apply(showing("hdmi1"))
        assertEquals(listOf(inputs[1]), model.marked())
        model.apply(showing("hdmi2"))
        assertEquals(listOf(inputs[2]), model.marked())
        // An app is in front, or the TV shows an input the list does not have.
        model.apply(showing(null))
        assertTrue(model.marked().isEmpty())
        model.apply(showing("component"))
        assertTrue(model.marked().isEmpty())
        assertEquals(InputPicker.Content.Inputs(inputs), model.screen.inputPicker?.content)
    }

    @Test
    fun choosingAnInputClosesTheListAndSwitchesTheTv() = runTest {
        val model = makeListModel()
        openList(model)
        model.chooseInput(inputs[2])
        assertNull(model.screen.inputPicker)
        settle()
        assertEquals(listOf(RecordingSink.Call.Inputs, RecordingSink.Call.SwitchInput("hdmi2")), sink.calls)
        assertEquals(0, model.screen.failureCount)
        assertNull(model.screen.toast)
    }

    @Test
    fun aFailedSwitchGivesTheErrorHapticAndAToast() = runTest {
        val model = makeListModel()
        sink.fail(RecordingSink.Call.SwitchInput("hdmi1"), TVError.Unreachable)
        openList(model)
        model.chooseInput(inputs[1])
        settle()
        assertEquals(1, model.screen.failureCount)
        assertEquals(RemoteIssue.Unreachable, model.screen.toast?.issue)
        // Only a refusal gets the input's own message; other failures say what any command would.
        assertEquals(RemoteToastMessage.Issue(RemoteIssue.Unreachable), model.screen.toast?.message)
    }

    @Test
    fun aRefusedSwitchSaysTheTvDidNotSwitch() = runTest {
        val model = makeListModel()
        sink.fail(RecordingSink.Call.SwitchInput("hdmi1"), TVError.Unsupported)
        openList(model)
        model.chooseInput(inputs[1])
        settle()
        assertEquals(1, model.screen.failureCount)
        assertEquals(RemoteIssue.Unsupported, model.screen.toast?.issue)
        assertEquals(RemoteToastMessage.InputNotSwitched, model.screen.toast?.message)
        assertNull(model.screen.toast?.action)
    }

    @Test
    fun aRefusedKeyAfterARefusedSwitchIsANewToast() = runTest {
        val model = makeListModel()
        sink.fail(RecordingSink.Call.SwitchInput("hdmi1"), TVError.Unsupported)
        sink.fail(tap(RemoteKey.Input), TVError.Unsupported)
        openList(model)
        model.chooseInput(inputs[1])
        settle()
        val refusedSwitch = model.screen.toast
        model.activate(RemoteKey.Input)
        settle()
        // A different message: TalkBack announces it again.
        assertEquals(RemoteToastMessage.Issue(RemoteIssue.Unsupported), model.screen.toast?.message)
        assertNotEquals(refusedSwitch?.id, model.screen.toast?.id)
        assertEquals(2, model.screen.failureCount)
    }

    @Test
    fun theSourceKeyRowClosesTheListAndPressesTheTvsKey() = runTest {
        val model = makeListModel()
        model.toggleNumberPad()
        openList(model)
        model.useTvSourceKey()
        assertNull(model.screen.inputPicker)
        assertFalse(model.screen.isNumberPadShown)
        settle()
        assertEquals(listOf(RecordingSink.Call.Inputs, tap(RemoteKey.Input)), sink.calls)
    }

    @Test
    fun aTvWithoutASourceKeyHasNoSourceKeyRow() = runTest {
        val model = makeListModel(rokuTvLike)
        openList(model)
        assertEquals(false, model.screen.inputPicker?.offersSourceKey)
        model.useTvSourceKey()
        settle()
        assertNotNull(model.screen.inputPicker)
        assertEquals(listOf(RecordingSink.Call.Inputs), sink.calls)
    }

    @Test
    fun aTvWithoutInputsShowsAnEmptyList() = runTest {
        val model = makeListModel()
        sink.tvInputs = emptyList()
        openList(model)
        assertEquals(InputPicker.Content.Inputs(emptyList()), model.screen.inputPicker?.content)
        assertEquals(0, model.screen.failureCount)
    }

    @Test
    fun aFailedLoadShowsInTheListAndTryAgainAsksAgain() = runTest {
        val model = makeListModel()
        sink.fail(RecordingSink.Call.Inputs, TVError.TimedOut)
        openList(model)
        assertEquals(InputPicker.Content.Failed(RemoteIssue.Unreachable), model.screen.inputPicker?.content)
        assertEquals(1, model.screen.failureCount)
        // The list shows the failure: a toast would be hidden behind it.
        assertNull(model.screen.toast)

        sink.succeed(RecordingSink.Call.Inputs)
        model.reloadInputs()
        assertEquals(InputPicker.Content.Loading, model.screen.inputPicker?.content)
        settle()
        assertEquals(InputPicker.Content.Inputs(inputs), model.screen.inputPicker?.content)
        assertEquals(listOf(RecordingSink.Call.Inputs, RecordingSink.Call.Inputs), sink.calls)
    }

    @Test
    fun eachInputIsListedOnceAndOnlyWithAnIdAndAName() {
        val listed = InputPicker.listing(
            listOf(
                TVInput(id = "hdmi1", name = "HDMI 1"),
                TVInput(id = "hdmi1", name = "HDMI 1 again"),
                TVInput(id = "", name = "No id"),
                TVInput(id = "hdmi3", name = " \n "),
                TVInput(id = "hdmi2", name = "HDMI 2"),
            ),
        )
        assertEquals(listOf(TVInput(id = "hdmi1", name = "HDMI 1"), TVInput(id = "hdmi2", name = "HDMI 2")), listed)
    }

    @Test
    fun aClosedListIgnoresALateAnswerAndLateTaps() = runTest {
        val model = makeListModel()
        model.activateSourceButton()
        model.closeSourceList()
        settle()
        assertNull(model.screen.inputPicker)

        model.chooseInput(inputs[1])
        model.useTvSourceKey()
        settle()
        val calls = sink.calls
        assertFalse(RecordingSink.Call.SwitchInput("hdmi1") in calls)
        assertFalse(tap(RemoteKey.Input) in calls)
    }

    @Test
    fun theListStaysWhileTheTvReconnectsAndClosesWhenItSleeps() = runTest {
        val model = makeListModel()
        openList(model)
        model.apply(ControllerState(connection = ConnectionState.Reconnecting(attempt = 1)))
        assertNotNull(model.screen.inputPicker)
        model.apply(ControllerState(connection = ConnectionState.Asleep))
        assertNull(model.screen.inputPicker)
    }
}
