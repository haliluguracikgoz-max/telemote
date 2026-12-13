import RemoteCore
import Testing

@testable import RemoteFeature

@Suite("Remote controls")
struct RemoteControlsTests {
    @Test func aFullRemoteShowsEveryGroup() {
        let controls = RemoteControls(supportedKeys: Fixtures.typicalKeys)
        #expect(controls.powerKey == .power)
        #expect(controls.hasDPad)
        #expect(controls.hasSelect)
        #expect(controls.navigationKeys == [.back, .home, .menu])
        #expect(controls.hasVolume)
        #expect(controls.hasMute)
        #expect(controls.hasChannel)
        #expect(controls.hasNumberPad)
        #expect(controls.hasPreviousChannel)
        #expect(controls.transportKeys == [.rewind, .playPause, .fastForward])
        #expect(controls.secondaryTransportKeys == [.skipBackward, .stop, .skipForward])
        #expect(controls.visibleKeys == Fixtures.typicalKeys)
    }

    @Test func incompleteGroupsStayHidden() {
        let keys: Set<RemoteKey> = [.up, .down, .left, .select, .volumeUp, .digit1, .digit2, .channelUp, .channelDown]
        let controls = RemoteControls(supportedKeys: keys)
        #expect(!controls.hasDPad)
        #expect(controls.hasSelect)
        #expect(!controls.hasVolume)
        #expect(!controls.hasNumberPad)
        #expect(controls.hasChannel)
        #expect(!controls.shows(.up))
        #expect(!controls.shows(.digit1))
        #expect(controls.shows(.channelUp))
    }

    @Test func separatePlayAndPauseWithoutAToggle() {
        let controls = RemoteControls(supportedKeys: [.play, .pause, .stop, .powerOff])
        #expect(controls.transportKeys == [.play, .pause])
        #expect(controls.secondaryTransportKeys == [.stop])
        #expect(controls.powerKey == .powerOff)
    }

    @Test func noKeysMeansAnEmptyRemote() {
        #expect(RemoteControls.empty.isEmpty)
        #expect(RemoteControls.empty.powerKey == nil)
        #expect(RemoteControls.empty.navigationKeys.isEmpty)
    }

    @Test func storedCapabilitiesImplyTheirKeys() {
        let keys = RemoteControls.impliedKeys(for: [.dpad, .volume, .mute, .mediaTransport])
        let controls = RemoteControls(supportedKeys: keys)
        #expect(controls.hasDPad)
        #expect(controls.hasVolume)
        #expect(controls.hasMute)
        #expect(controls.transportKeys == [.rewind, .playPause, .fastForward])
        #expect(!controls.hasChannel)
        #expect(!controls.hasNumberPad)
        #expect(controls.powerKey == nil)
    }

    @Test(arguments: [
        (RemoteKey.up, PressBehavior.repeating),
        (RemoteKey.volumeDown, PressBehavior.repeating),
        (RemoteKey.fastForward, PressBehavior.repeating),
        (RemoteKey.select, PressBehavior.longPress),
        (RemoteKey.home, PressBehavior.tap),
        (RemoteKey.power, PressBehavior.tap),
        (RemoteKey.digit5, PressBehavior.tap),
    ])
    func pressBehaviorFollowsTheKeyAndTheTV(key: RemoteKey, expected: PressBehavior) {
        let holdable: Set<RemoteKey> = [.select, .power, .up]
        #expect(PressBehavior(key: key, holdableKeys: holdable) == expected)
    }
}

@Suite("Connection chip and issues")
struct ConnectionChipTests {
    @Test func connectedHasNoAction() {
        let chip = ConnectionChip(connection: .connected, canWake: true, isWaking: true)
        #expect(chip.status == .connected)
        #expect(chip.action == nil)
        #expect(chip.tone == .positive)
    }

    @Test func asleepOffersWakeOnlyWhenPossible() {
        #expect(ConnectionChip(connection: .asleep, canWake: true).action == .wake)
        #expect(ConnectionChip(connection: .asleep, canWake: false).action == .reconnect)
        #expect(ConnectionChip(connection: .asleep, canWake: true).tone == .inactive)
    }

    @Test func wakingAndReconnectingShowProgress() {
        let waking = ConnectionChip(connection: .asleep, canWake: true, isWaking: true)
        #expect(waking.status == .waking)
        #expect(waking.action == nil)
        #expect(waking.tone == .progress)
        let retrying = ConnectionChip(connection: .failed(.timedOut), canWake: false, isReconnecting: true)
        #expect(retrying.status == .reconnecting)
        #expect(retrying.tone == .progress)
    }

    @Test func failuresOfferTheRightWayOut() {
        #expect(ConnectionChip(connection: .failed(.unauthorized), canWake: false).action == .pairAgain)
        #expect(ConnectionChip(connection: .failed(.unreachable), canWake: false).action == .reconnect)
        let unexpectedReply = ConnectionChip(connection: .failed(.protocolViolation("Bad frame")), canWake: false)
        #expect(unexpectedReply.action == .reconnect)
        #expect(ConnectionChip(connection: .failed(.limitedMode), canWake: false).action == .troubleshoot)
        #expect(ConnectionChip(connection: .failed(.certificateChanged), canWake: false).tone == .critical)
        let paused = ConnectionChip(connection: .failed(.disabledRemotely), canWake: false)
        #expect(paused.status == .paused)
        #expect(paused.action == nil)
        #expect(paused.tone == .attention)
        #expect(ConnectionChip(connection: .pairing(.acceptOnTV), canWake: false).action == nil)
    }

    @Test func availabilityFollowsTheConnection() {
        #expect(RemoteAvailability(.reconnecting(attempt: 2)) == .ready)
        #expect(RemoteAvailability(.disconnected) == .ready)
        #expect(RemoteAvailability(.asleep) == .asleep)
        #expect(RemoteAvailability(.pairing(.acceptOnTV)) == .unavailable)
        #expect(RemoteAvailability(.failed(.unreachable)) == .unavailable)
    }

    @Test func issuesGroupErrorsAndPickActions() {
        #expect(RemoteIssue(.connectionRefused) == .unreachable)
        #expect(RemoteIssue(.pairingTimedOut) == .unansweredPrompt)
        #expect(RemoteIssue(.invalidPairingCode) == .unreachable)
        #expect(RemoteIssue(.unauthorized) == .pairingLost)
        #expect(RemoteIssue(.protocolViolation("Bad frame")) == .unexpectedReply)
        #expect(RemoteIssue(.disabledRemotely) == .pausedRemotely)
        #expect(RemoteIssue(.cancelled) == nil)
        #expect(RemoteIssue.unreachable.action == .troubleshoot)
        #expect(RemoteIssue.pairingLost.action == .pairAgain)
        #expect(RemoteIssue.unsupported.action == nil)
    }
}

@Suite("Engine command sink")
struct EngineCommandSinkTests {
    @Test func pressesReachTheTVInOrder() async throws {
        let tv = FakeController()
        let sink = EngineCommandSink(engine: CommandEngine(controller: tv))
        try await sink.tap(.home)
        // OK neither repeats nor is held natively by this TV: holding it is one tap.
        try await sink.hold(.select)
        try await sink.release(.select)
        #expect(await tv.performed == [.key(.home, .tap), .key(.select, .tap)])
        await #expect(throws: TVError.unsupported) {
            try await sink.wake()
        }
    }
}
