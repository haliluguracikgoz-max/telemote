import Foundation
import RemoteCore
import Testing

@testable import RemoteFeature

/// A kind of TV, with the keys and capabilities its adapter reports, and the Source key it gets.
struct SourceCase: Sendable, CustomTestStringConvertible {
    let name: String
    let keys: Set<RemoteKey>
    let capabilities: Set<Capability>
    let expected: SourceButton?

    var testDescription: String {
        name
    }
}

private let keysWithSource = Fixtures.typicalKeys.union([.input])

/// Samsung: KEY_SOURCE, and no input list over its remote protocol.
private let samsungLike = SourceCase(
    name: "Samsung-like TV",
    keys: keysWithSource,
    capabilities: [.dpad, .volume, .mute, .channel, .numberPad, .mediaTransport, .power, .powerOn],
    expected: .key
)

/// LG webOS: INPUT_HUB, and the external input list.
private let lgLike = SourceCase(
    name: "LG-like TV",
    keys: keysWithSource,
    capabilities: [.dpad, .numberPad, .mediaTransport, .channel, .pointer, .appList, .inputList, .inputSwitch],
    expected: .list(hasSourceKey: true)
)

/// A Roku TV lists its inputs (tvinput.* apps) but has no Source key.
private let rokuTVLike = SourceCase(
    name: "Roku-TV-like TV",
    keys: Fixtures.typicalKeys,
    capabilities: [.dpad, .volume, .mute, .power, .appList, .appLaunch, .inputList, .inputSwitch],
    expected: .list(hasSourceKey: false)
)

private let sourceCases: [SourceCase] = [
    samsungLike,
    lgLike,
    rokuTVLike,
    // A Roku player has no inputs of its own.
    SourceCase(
        name: "Roku-player-like TV",
        keys: Fixtures.typicalKeys,
        capabilities: [.dpad, .mediaTransport, .keyboard, .appList, .appLaunch],
        expected: nil
    ),
    // Android TV Remote v2 cannot send TV_INPUT.
    SourceCase(
        name: "Android-TV-like TV",
        keys: Fixtures.typicalKeys,
        capabilities: [.dpad, .volume, .mute, .mediaTransport, .appLaunch],
        expected: nil
    ),
    SourceCase(
        name: "Demo TV",
        keys: keysWithSource,
        capabilities: [.dpad, .volume, .mute, .channel, .numberPad, .appList, .inputList, .inputSwitch],
        expected: .list(hasSourceKey: true)
    ),
    SourceCase(
        name: "TV that lists its inputs but cannot switch",
        keys: keysWithSource,
        capabilities: [.dpad, .inputList],
        expected: .key
    ),
    SourceCase(
        name: "TV that switches inputs but cannot list them",
        keys: Fixtures.typicalKeys,
        capabilities: [.dpad, .inputSwitch],
        expected: nil
    ),
]

/// #27: the Source key shows for every TV that can switch its source, and only for those.
@MainActor
@Suite("Remote Source key", .timeLimit(.minutes(1)))
struct RemoteSourceKeyTests {
    let sink = RecordingSink()
    let scheduler = ManualScheduler()

    private func makeModel(_ tv: SourceCase, connection: ConnectionState = .connected) -> RemoteScreenModel {
        RemoteScreenModel(
            device: Fixtures.device,
            state: ControllerState(connection: connection, capabilities: tv.capabilities, supportedKeys: tv.keys),
            sink: sink,
            scheduler: scheduler
        )
    }

    @Test(arguments: sourceCases)
    func eachTVGetsTheSourceKeyItCanUse(tv: SourceCase) {
        let controls = RemoteControls(supportedKeys: tv.keys, capabilities: tv.capabilities)
        #expect(controls.source == tv.expected)
        // The TV's own Source key can be pressed: from the key, or from the list's TV menu row.
        #expect(controls.shows(.input) == tv.keys.contains(.input))
        #expect(makeModel(tv).sourceButton == tv.expected)
    }

    @Test func theSavedCapabilitiesDrawTheSourceKeyUntilTheTVReportsItsOwn() {
        var device = Fixtures.device
        device.capabilities = [.dpad, .inputList, .inputSwitch]
        device.supportedKeys = Fixtures.typicalKeys
        let model = RemoteScreenModel(
            device: device,
            state: ControllerState(connection: .connecting),
            sink: sink,
            scheduler: scheduler
        )
        #expect(model.sourceButton == .list(hasSourceKey: false))

        // After a TV update, the TV no longer lists its inputs.
        model.apply(
            ControllerState(connection: .connected, capabilities: [.dpad], supportedKeys: Fixtures.typicalKeys)
        )
        #expect(model.sourceButton == nil)
    }

    @Test(arguments: [ConnectionState.asleep, .failed(.unauthorized), .failed(.timedOut), .pairing(.acceptOnTV)])
    func theSourceKeyHidesWhileAPanelShows(connection: ConnectionState) {
        let model = makeModel(lgLike, connection: connection)
        #expect(model.panel != nil)
        #expect(model.sourceButton == nil)
        model.activateSourceButton()
        #expect(model.inputPicker == nil)
    }

    @Test func aTVWithoutASourceListGetsItsSourceKeyAndTheRemoteStays() async {
        let model = makeModel(samsungLike)
        let routes = RouteRecorder()
        model.onRoute = { routes.record($0) }
        model.toggleNumberPad()
        model.activateSourceButton()
        // No sheet and no navigation: the user answers whatever the TV shows with the D-pad and OK,
        // so the D-pad takes the number pad's place.
        #expect(model.inputPicker == nil)
        #expect(!model.isNumberPadShown)
        await model.waitUntilIdle()
        #expect(await sink.calls == [.tap(.input)])
        #expect(routes.routes.isEmpty)
    }

    @Test func aFailedSourceKeyGivesTheErrorHapticAndAToast() async {
        let model = makeModel(samsungLike)
        await sink.fail(.tap(.input), with: .unreachable)
        model.activateSourceButton()
        await model.waitUntilIdle()
        #expect(model.failureCount == 1)
        #expect(model.toast?.issue == .unreachable)
        #expect(model.toast?.message == .issue(.unreachable))
    }

    @Test func aRefusedSourceKeySpeaksOfTheKeyNotOfAnInput() async {
        let model = makeModel(samsungLike)
        await sink.fail(.tap(.input), with: .unsupported)
        model.activateSourceButton()
        await model.waitUntilIdle()
        #expect(model.toast?.message == .issue(.unsupported))
    }
}

/// #27: the list of the TV's inputs, from the Source key.
@MainActor
@Suite("Remote Source list", .timeLimit(.minutes(1)))
struct RemoteSourceListTests {
    let sink = RecordingSink()
    let scheduler = ManualScheduler()
    let clock = ReviewClock()

    private let inputs = [
        TVInput(id: "tv", name: "Live TV"),
        TVInput(id: "hdmi1", name: "HDMI 1"),
        TVInput(id: "hdmi2", name: "Game Console"),
    ]

    private func makeModel(
        _ tv: SourceCase = lgLike,
        reviewPrompter: ReviewPrompter? = nil
    ) async -> RemoteScreenModel {
        await sink.setInputs(inputs)
        return RemoteScreenModel(
            device: Fixtures.device,
            state: ControllerState(connection: .connected, capabilities: tv.capabilities, supportedKeys: tv.keys),
            sink: sink,
            scheduler: scheduler,
            reviewPrompter: reviewPrompter
        )
    }

    /// A connected LG-like TV that shows the input with `currentInputID` (nil: unknown, or an app).
    private func showing(_ currentInputID: String?) -> ControllerState {
        ControllerState(
            connection: .connected,
            capabilities: lgLike.capabilities,
            supportedKeys: lgLike.keys,
            currentInputID: currentInputID
        )
    }

    /// Opens the list and waits for the TV's answer.
    private func openList(_ model: RemoteScreenModel) async {
        model.activateSourceButton()
        await model.waitUntilIdle()
    }

    @Test func theListShowsTheTVsInputsInItsOrder() async {
        let model = await makeModel()
        model.activateSourceButton()
        #expect(model.inputPicker == InputPicker(content: .loading, offersSourceKey: true))
        await model.waitUntilIdle()
        #expect(model.inputPicker == InputPicker(content: .inputs(inputs), offersSourceKey: true))
        #expect(await sink.calls == [.inputs])
        #expect(model.failureCount == 0)
    }

    @Test func theMarkFollowsTheInputTheTVShows() async {
        let model = await makeModel()
        await openList(model)
        // The TV does not say which input it shows: no mark.
        #expect(inputs.filter { model.isCurrent($0) }.isEmpty)

        model.apply(showing("hdmi1"))
        #expect(inputs.filter { model.isCurrent($0) } == [inputs[1]])
        model.apply(showing("hdmi2"))
        #expect(inputs.filter { model.isCurrent($0) } == [inputs[2]])
        // An app is in front, or the TV shows an input the list does not have.
        model.apply(showing(nil))
        #expect(inputs.filter { model.isCurrent($0) }.isEmpty)
        model.apply(showing("component"))
        #expect(inputs.filter { model.isCurrent($0) }.isEmpty)
        #expect(model.inputPicker?.content == .inputs(inputs))
    }

    @Test func choosingAnInputClosesTheListAndSwitchesTheTV() async {
        let model = await makeModel()
        await openList(model)
        model.chooseInput(inputs[2])
        #expect(model.inputPicker == nil)
        await model.waitUntilIdle()
        #expect(await sink.calls == [.inputs, .switchInput("hdmi2")])
        #expect(model.failureCount == 0)
        #expect(model.toast == nil)
    }

    @Test func aFailedSwitchGivesTheErrorHapticAndAToast() async {
        let model = await makeModel()
        await sink.fail(.switchInput("hdmi1"), with: .unreachable)
        await openList(model)
        model.chooseInput(inputs[1])
        await model.waitUntilIdle()
        #expect(model.failureCount == 1)
        #expect(model.toast?.issue == .unreachable)
        // Only a refusal gets the input's own message; other failures say what any command would.
        #expect(model.toast?.message == .issue(.unreachable))
    }

    @Test func aRefusedSwitchSaysTheTVDidNotSwitch() async {
        let model = await makeModel()
        await sink.fail(.switchInput("hdmi1"), with: .unsupported)
        await openList(model)
        model.chooseInput(inputs[1])
        await model.waitUntilIdle()
        #expect(model.failureCount == 1)
        #expect(model.toast?.issue == .unsupported)
        #expect(model.toast?.message == .inputNotSwitched)
        #expect(model.toast?.action == nil)
    }

    @Test func aRefusedKeyAfterARefusedSwitchIsANewToast() async {
        let model = await makeModel()
        await sink.fail(.switchInput("hdmi1"), with: .unsupported)
        await sink.fail(.tap(.input), with: .unsupported)
        await openList(model)
        model.chooseInput(inputs[1])
        await model.waitUntilIdle()
        let refusedSwitch = model.toast
        model.activate(.input)
        await model.waitUntilIdle()
        // A different message: VoiceOver announces it again.
        #expect(model.toast?.message == .issue(.unsupported))
        #expect(model.toast?.id != refusedSwitch?.id)
        #expect(model.failureCount == 2)
    }

    @Test func theSourceKeyRowClosesTheListAndPressesTheTVsKey() async {
        let model = await makeModel()
        model.toggleNumberPad()
        await openList(model)
        model.useTVSourceKey()
        #expect(model.inputPicker == nil)
        #expect(!model.isNumberPadShown)
        await model.waitUntilIdle()
        #expect(await sink.calls == [.inputs, .tap(.input)])
    }

    @Test func aTVWithoutASourceKeyHasNoSourceKeyRow() async {
        let model = await makeModel(rokuTVLike)
        await openList(model)
        #expect(model.inputPicker?.offersSourceKey == false)
        model.useTVSourceKey()
        await model.waitUntilIdle()
        #expect(model.inputPicker != nil)
        #expect(await sink.calls == [.inputs])
    }

    @Test func aTVWithoutInputsShowsAnEmptyList() async {
        let model = await makeModel()
        await sink.setInputs([])
        await openList(model)
        #expect(model.inputPicker?.content == .inputs([]))
        #expect(model.failureCount == 0)
    }

    @Test func aFailedLoadShowsInTheListAndTryAgainAsksAgain() async {
        let model = await makeModel()
        await sink.fail(.inputs, with: .timedOut)
        await openList(model)
        #expect(model.inputPicker?.content == .failed(.unreachable))
        #expect(model.failureCount == 1)
        // The list shows the failure: a toast would be hidden behind it.
        #expect(model.toast == nil)

        await sink.succeed(.inputs)
        model.reloadInputs()
        #expect(model.inputPicker?.content == .loading)
        await model.waitUntilIdle()
        #expect(model.inputPicker?.content == .inputs(inputs))
        #expect(await sink.calls == [.inputs, .inputs])
    }

    @Test func eachInputIsListedOnceAndOnlyWithAnIdAndAName() {
        let listed = InputPicker.listing([
            TVInput(id: "hdmi1", name: "HDMI 1"),
            TVInput(id: "hdmi1", name: "HDMI 1 again"),
            TVInput(id: "", name: "No id"),
            TVInput(id: "hdmi3", name: " \n "),
            TVInput(id: "hdmi2", name: "HDMI 2"),
        ])
        #expect(listed == [TVInput(id: "hdmi1", name: "HDMI 1"), TVInput(id: "hdmi2", name: "HDMI 2")])
    }

    @Test func aClosedListIgnoresALateAnswerAndLateTaps() async {
        let model = await makeModel()
        model.activateSourceButton()
        model.closeSourceList()
        await model.waitUntilIdle()
        await Task.yield()
        #expect(model.inputPicker == nil)

        model.chooseInput(inputs[1])
        model.useTVSourceKey()
        await model.waitUntilIdle()
        let calls = await sink.calls
        #expect(!calls.contains(.switchInput("hdmi1")))
        #expect(!calls.contains(.tap(.input)))
    }

    @Test func theListStaysWhileTheTVReconnectsAndClosesWhenItSleeps() async {
        let model = await makeModel()
        await openList(model)
        model.apply(ControllerState(connection: .reconnecting(attempt: 1)))
        #expect(model.inputPicker != nil)
        model.apply(ControllerState(connection: .asleep))
        #expect(model.inputPicker == nil)
    }

    @Test func theRatingPromptWaitsWhileTheListShows() async throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try #require(TimeZone(secondsFromGMT: 0))
        let clock = self.clock
        let seasoned = ReviewRecord(
            activeDays: 3,
            lastActiveDay: ReviewDay(year: 2027, month: 1, day: 15),
            successfulCommands: 20
        )
        let prompter = ReviewPrompter(
            store: InMemoryReviewRecordStore(seasoned),
            appVersion: "1.0",
            calendar: calendar,
            now: { clock.now }
        )
        let model = await makeModel(reviewPrompter: prompter)
        for _ in 0..<10 {
            model.activate(.home)
            await model.waitUntilIdle()
        }
        await openList(model)
        scheduler.advance(by: .seconds(10))
        #expect(model.reviewRequestCount == 0)

        model.closeSourceList()
        model.activate(.home)
        await model.waitUntilIdle()
        scheduler.advance(by: .seconds(10))
        #expect(model.reviewRequestCount == 1)
    }
}

/// A connected TV with inputs: lists them, and records what it is sent.
private actor InputTV: TVController {
    nonisolated let device = Fixtures.device
    private(set) var performed: [Command] = []

    var state: ControllerState {
        ControllerState(connection: .connected)
    }

    func stateUpdates() -> AsyncStream<ControllerState> {
        AsyncStream { $0.finish() }
    }

    func connect(pairing: (any PairingInteraction)?) async throws {}

    func disconnect() async {}

    func perform(_ command: Command) async throws {
        performed.append(command)
    }

    func inputs() async throws -> [TVInput] {
        [TVInput(id: "hdmi1", name: "HDMI 1")]
    }
}

@Suite("Engine command sink, inputs")
struct EngineCommandSinkInputTests {
    @Test func theSinkAsksTheTVForItsInputsAndSwitchesThroughTheEngine() async throws {
        let tv = InputTV()
        let sink = EngineCommandSink(engine: CommandEngine(controller: tv), controller: tv)
        #expect(try await sink.inputs() == [TVInput(id: "hdmi1", name: "HDMI 1")])
        try await sink.switchInput(id: "hdmi1")
        #expect(await tv.performed == [.switchInput(id: "hdmi1")])
    }

    @Test func withoutItsTVTheSinkCannotListInputs() async {
        let sink = EngineCommandSink(engine: CommandEngine(controller: InputTV()))
        await #expect(throws: TVError.unsupported) {
            try await sink.inputs()
        }
    }
}
