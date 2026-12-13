import Foundation
import RemoteCore

/// The virtual TV behind Demo TV mode (spec 8.4). It needs no network and reacts to every
/// command the way a TV does: power, volume and mute, channels and typed channel numbers,
/// inputs, apps on a home grid, playback, a quick settings menu and a search field the phone's
/// keyboard types into. The app draws its screen from `screenUpdates()`.
///
/// Make one per demo device and keep it (`DemoTVStation` does): the session drives it as a
/// `TVController`, and the Demo TV view follows the same instance.
public actor DemoTVController: TVController {
    /// The fixed identifier of the Demo TV.
    public static let deviceID = DeviceID(rawValue: "demo-tv")

    /// What the Demo TV supports.
    public static let capabilities: Set<Capability> = [
        .dpad, .volume, .absoluteVolume, .mute, .channel, .power, .powerOn, .numberPad, .mediaTransport,
        .keyboard, .touchpad, .appList, .appLaunch, .channelList, .inputList, .inputSwitch, .screenOff,
    ]

    /// The keys the Demo TV accepts. None has a native press-and-hold, so the command engine
    /// repeats arrows, volume and channel keys while they are held.
    public static let supportedKeys: Set<RemoteKey> = {
        var keys: Set<RemoteKey> = [
            .up, .down, .left, .right, .select, .back, .home, .menu, .exit, .info,
            .volumeUp, .volumeDown, .mute, .channelUp, .channelDown, .previousChannel,
            .power, .powerOff, .powerOn, .input, .search,
            .play, .pause, .playPause, .stop, .rewind, .fastForward, .skipBackward, .skipForward,
        ]
        keys.formUnion((0...9).compactMap { RemoteKey.digit($0) })
        return keys
    }()

    /// How long the TV waits for another digit before it tunes a typed channel number.
    public static let digitTimeout = Duration.seconds(2)
    /// How long the volume, channel, input and playback displays stay on screen.
    public static let hudDuration = Duration.seconds(3)

    /// The Demo TV's device record for the TV list. `name` is shown to the user: pass it localized.
    public static func makeDevice(name: String) -> TVDevice {
        TVDevice(
            id: deviceID,
            tvProtocol: .demo,
            name: name,
            host: "demo.invalid",
            capabilities: capabilities
        )
    }

    public nonisolated let device: TVDevice
    private var tv: DemoTVState
    private var isConnected = false
    private let clock: any Clock<Duration>
    private let now: @Sendable () -> Date
    private let controllerStates: StateBroadcaster<ControllerState>
    private nonisolated let screens: StateBroadcaster<DemoTVState>
    private var digitTimer: Task<Void, Never>?
    private var digitGeneration = 0
    private var hudTimer: Task<Void, Never>?

    /// - Parameters:
    ///   - device: the demo device, usually from `makeDevice(name:)`.
    ///   - names: app, channel and input names in the user's language.
    ///   - clock: times the digit entry and the displays.
    ///   - now: the wall clock for playback positions.
    public init(
        device: TVDevice,
        names: DemoTVNames,
        clock: any Clock<Duration> = ContinuousClock(),
        now: @escaping @Sendable () -> Date = { Date() }
    ) {
        self.device = device
        self.clock = clock
        self.now = now
        let initial = DemoTVState(names: names)
        tv = initial
        controllerStates = StateBroadcaster(initial.controllerState(isConnected: false))
        screens = StateBroadcaster(initial)
    }

    // MARK: - TVController

    public var state: ControllerState {
        controllerStates.value
    }

    public func stateUpdates() -> AsyncStream<ControllerState> {
        controllerStates.stream()
    }

    /// The Demo TV needs no pairing: it connects at once, unless the caller was cancelled.
    public func connect(pairing: (any PairingInteraction)?) async throws {
        guard !Task.isCancelled else { throw TVError.cancelled }
        isConnected = true
        publish()
    }

    /// Closes the connection; the TV keeps what it shows.
    public func disconnect() async {
        isConnected = false
        publish()
    }

    public func perform(_ command: Command) async throws {
        guard isConnected else { throw TVError.unreachable }
        let before = tv
        defer { didChange(from: before) }
        try tv.perform(command, at: now())
    }

    public func apps() async throws -> [TVApp] {
        guard isConnected else { throw TVError.unreachable }
        let names = tv.names
        return DemoApp.allCases.map { TVApp(id: $0.rawValue, name: names.name(of: $0)) }
    }

    public func inputs() async throws -> [TVInput] {
        guard isConnected else { throw TVError.unreachable }
        let names = tv.names
        return DemoInput.allCases.map { TVInput(id: $0.rawValue, name: names.name(of: $0)) }
    }

    public func channels() async throws -> [TVChannel] {
        guard isConnected else { throw TVError.unreachable }
        let names = tv.names
        return DemoChannel.lineup.map { channel in
            TVChannel(id: channel.id, number: String(channel.number), name: names.name(of: channel.genre))
        }
    }

    // MARK: - The virtual screen

    /// What the Demo TV shows now.
    public var screen: DemoTVState {
        tv
    }

    /// Every change to what the Demo TV shows, starting with the current state.
    public nonisolated func screenUpdates() -> AsyncStream<DemoTVState> {
        screens.stream()
    }

    /// Uses `names` from now on: the app passes them in the user's language.
    public func setNames(_ names: DemoTVNames) {
        guard names != tv.names else { return }
        tv.names = names
        publish()
    }

    // MARK: - Timers

    /// Starts or stops the digit timer and the display timer after a change, then publishes it.
    private func didChange(from before: DemoTVState) {
        if tv.enteredDigits.isEmpty {
            digitTimer?.cancel()
            digitTimer = nil
        } else if tv.enteredDigits != before.enteredDigits {
            restartDigitTimer()
        }
        if let hud = tv.hud {
            if hud != before.hud {
                restartHUDTimer(sequence: hud.sequence)
            }
        } else {
            hudTimer?.cancel()
            hudTimer = nil
        }
        publish()
    }

    private func restartDigitTimer() {
        digitTimer?.cancel()
        digitGeneration += 1
        let generation = digitGeneration
        let clock = self.clock
        let delay = Self.digitTimeout
        digitTimer = Task { [weak self] in
            do {
                try await clock.sleep(for: delay)
            } catch {
                return
            }
            guard let self else { return }
            await self.digitTimeoutElapsed(generation)
        }
    }

    private func digitTimeoutElapsed(_ generation: Int) {
        guard generation == digitGeneration, !tv.enteredDigits.isEmpty else { return }
        let before = tv
        tv.commitDigits()
        didChange(from: before)
    }

    private func restartHUDTimer(sequence: Int) {
        hudTimer?.cancel()
        let clock = self.clock
        let delay = Self.hudDuration
        hudTimer = Task { [weak self] in
            do {
                try await clock.sleep(for: delay)
            } catch {
                return
            }
            guard let self else { return }
            await self.hudTimeElapsed(sequence)
        }
    }

    private func hudTimeElapsed(_ sequence: Int) {
        let before = tv
        tv.hideHUD(sequence: sequence)
        guard tv != before else { return }
        didChange(from: before)
    }

    private func publish() {
        let snapshot = tv.controllerState(isConnected: isConnected)
        if snapshot != controllerStates.value {
            controllerStates.send(snapshot)
        }
        screens.send(tv)
    }
}
