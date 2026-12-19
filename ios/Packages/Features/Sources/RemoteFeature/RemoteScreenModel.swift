import Foundation
import Observation
import RemoteCore

/// The remote screen: which controls to show, what each press sends, the connection chip and the
/// error toast. What it shows comes from the TV's `ControllerState`.
///
/// Wire each key's button to `press(_:isPressed:)` (finger down and up) and `activate(_:)` (the
/// button's action, which VoiceOver, Switch Control and keyboards trigger too). Call
/// `releaseAll()` when the screen disappears or the app moves to the background, and
/// `didEnterBackground()` once it is in the background. Commands reach the `RemoteCommandSink`
/// one at a time, in the order they were pressed.
@MainActor
@Observable
public final class RemoteScreenModel {
    /// The TV this remote drives (its name may change while the screen is open).
    public private(set) var device: TVDevice
    /// The latest snapshot from the TV.
    public private(set) var state: ControllerState
    /// The controls to show, from the TV's live keys. Before it reports them, they come from the
    /// keys it reported at its last connection (`TVDevice.supportedKeys`), so a known TV shows its
    /// remote at once; for a TV never connected, from the keys its capabilities imply.
    public private(set) var controls: RemoteControls
    /// The message about the last failed command, until it times out or is dismissed. Show
    /// `visibleToast`: some panels say it better.
    public private(set) var toast: RemoteToast?
    /// Goes up by one for every failed command: play the error haptic when it changes.
    public internal(set) var failureCount = 0
    /// Goes up by one when a held key becomes a long press: play a firm haptic when it changes.
    public internal(set) var longPressCount = 0
    /// Goes up by one each time the remote should ask for an App Store rating: call SwiftUI's
    /// `requestReview` when it changes (`ReviewPrompter` decides when).
    public internal(set) var reviewRequestCount = 0
    /// A wake the user asked for is in progress.
    public private(set) var isWaking = false
    /// A reconnect the user asked for is in progress.
    public private(set) var isReconnecting = false
    /// The number pad is shown in place of the D-pad (`RemoteLayout.NumberPadPlacement.swapsWithDPad`).
    public private(set) var isNumberPadShown = false
    /// Toasts stay until dismissed (while VoiceOver runs): see `setKeepsToastsVisible(_:)`.
    public private(set) var keepsToastsVisible = false
    /// The capabilities the TV reported last (they are empty while it is not connected).
    public private(set) var reportedCapabilities: Set<Capability>
    /// The Source list while it shows (#27): present it as a sheet while it is not nil, and call
    /// `closeSourceList()` when the user dismisses the sheet.
    public internal(set) var inputPicker: InputPicker?
    /// Called when the user picks something that leaves the remote: troubleshooting or pairing.
    @ObservationIgnored public var onRoute: (@MainActor (RemoteRoute) -> Void)?

    let sink: any RemoteCommandSink
    let scheduler: any RemoteScheduler
    let timing: RemoteTiming
    /// Counts commands for the rating prompt; nil for the Demo TV, whose commands reach no real TV.
    let reviewPrompter: ReviewPrompter?
    @ObservationIgnored var reviewPause: RemoteScheduledWork?
    @ObservationIgnored var cycles: [RemoteKey: PressCycle] = [:]
    @ObservationIgnored var nextCycleID = 0
    @ObservationIgnored var inputsTask: Task<Void, Never>?
    @ObservationIgnored private var reportedKeys: Set<RemoteKey>
    @ObservationIgnored private var pending: [QueuedCommand] = []
    @ObservationIgnored private var drainTask: Task<Void, Never>?
    @ObservationIgnored private var activityTask: Task<Void, Never>?
    @ObservationIgnored private var toastTimeout: RemoteScheduledWork?
    @ObservationIgnored private var nextToastID = 1

    /// - Parameters:
    ///   - state: the TV's current snapshot; later ones come through `apply(_:)` or `follow(_:)`.
    ///   - scheduler: nil schedules with the continuous clock.
    ///   - reviewPrompter: the app's rating prompt (#23); the Demo TV never counts toward it.
    public init(
        device: TVDevice,
        state: ControllerState = ControllerState(),
        sink: any RemoteCommandSink,
        timing: RemoteTiming = RemoteTiming(),
        scheduler: (any RemoteScheduler)? = nil,
        reviewPrompter: ReviewPrompter? = nil
    ) {
        self.device = device
        self.state = state
        self.sink = sink
        self.timing = timing
        self.scheduler = scheduler ?? ClockScheduler()
        self.reviewPrompter = device.tvProtocol == .demo ? nil : reviewPrompter
        reportedKeys = state.supportedKeys
        reportedCapabilities = state.capabilities
        controls = Self.makeControls(
            for: device,
            reportedKeys: state.supportedKeys,
            reportedCapabilities: state.capabilities
        )
    }

    // MARK: - What the screen shows

    /// Whether the controls can reach the TV.
    public var availability: RemoteAvailability {
        RemoteAvailability(state.connection)
    }

    /// The TV can be woken: it supports power on and its MAC address is known (Wake-on-LAN).
    public var canWake: Bool {
        device.macAddress != nil && (device.capabilities.contains(.powerOn) || reportedCapabilities.contains(.powerOn))
    }

    /// The connection chip.
    public var chip: ConnectionChip {
        ConnectionChip(
            connection: state.connection,
            canWake: canWake,
            isWaking: isWaking,
            isReconnecting: isReconnecting
        )
    }

    /// The power button, when pressing it can do something now.
    public var powerButton: PowerButton? {
        switch availability {
        case .ready: controls.powerKey.map(PowerButton.key)
        case .asleep: canWake ? .wake : nil
        case .unavailable: nil
        }
    }

    // MARK: - Following the TV

    /// Applies a new snapshot from the TV.
    public func apply(_ newState: ControllerState) {
        // A toast the panel kept hidden must not turn up once the panel is gone.
        let wasToastHidden = toast != visibleToast
        state = newState
        reviewPrompter?.connectionChanged(newState.connection)
        if !newState.supportedKeys.isEmpty {
            reportedKeys = newState.supportedKeys
        }
        if !newState.capabilities.isEmpty, newState.capabilities != reportedCapabilities {
            reportedCapabilities = newState.capabilities
        }
        refreshControls()
        if wasToastHidden || (newState.connection == .connected && toast?.issue == .unreachable) {
            dismissToast()
        }
        if availability != .ready {
            releaseAll()
        }
    }

    /// Keeps the TV's details current (name, room, saved capabilities and keys). Ignores other TVs.
    public func update(_ newDevice: TVDevice) {
        guard newDevice.id == device.id, newDevice != device else { return }
        device = newDevice
        refreshControls()
    }

    /// Applies every snapshot until `updates` finishes (run it in the view's task).
    public func follow(_ updates: AsyncStream<ControllerState>) async {
        for await snapshot in updates {
            apply(snapshot)
        }
    }

    /// Follows the app's session (`SessionManager.stateUpdates()`), for this TV only.
    public func follow(_ updates: AsyncStream<SessionState>) async {
        for await session in updates {
            guard let sessionDevice = session.device, sessionDevice.id == device.id else { continue }
            update(sessionDevice)
            apply(session.controller)
        }
    }

    // MARK: - Buttons other than keys

    /// The power button's action: the key, or waking the TV.
    public func activatePowerButton() {
        switch powerButton {
        case .key(let key): activate(key)
        case .wake: wakeTV()
        case nil: break
        }
    }

    /// The connection chip's button.
    public func performChipAction() {
        switch chip.action {
        case .wake: wakeTV()
        case .reconnect: reconnect()
        case .pairAgain: onRoute?(.pairAgain(device.id))
        case .troubleshoot: onRoute?(.troubleshooting(device.tvProtocol, state.connection.failure))
        case nil: break
        }
    }

    /// The toast's button: troubleshooting or pairing, then the toast goes away.
    public func performToastAction() {
        guard let toast, let action = toast.action else { return }
        dismissToast()
        switch action {
        case .troubleshoot: onRoute?(.troubleshooting(device.tvProtocol, toast.error))
        case .pairAgain: onRoute?(.pairAgain(device.id))
        }
    }

    public func dismissToast() {
        toastTimeout?.cancel()
        toastTimeout = nil
        toast = nil
    }

    /// Keeps toasts until they are dismissed: pass true while VoiceOver is running.
    public func setKeepsToastsVisible(_ keeps: Bool) {
        guard keeps != keepsToastsVisible else { return }
        keepsToastsVisible = keeps
        scheduleToastTimeout()
    }

    /// Shows or hides the number pad in place of the D-pad.
    public func toggleNumberPad() {
        guard controls.hasNumberPad else { return }
        isNumberPadShown.toggle()
    }

    /// Wakes the TV (Wake-on-LAN, then reconnect). Does nothing when it cannot be woken.
    public func wakeTV() {
        guard canWake, !isWaking else { return }
        isWaking = true
        runActivity({ try await $0.wake() }, then: { $0.isWaking = false })
    }

    /// Tries to connect again now.
    public func reconnect() {
        guard !isReconnecting else { return }
        isReconnecting = true
        runActivity({ try await $0.reconnect() }, then: { $0.isReconnecting = false })
    }

    // MARK: - Sending

    /// Queues `command` behind every earlier one.
    func enqueue(_ command: QueuedCommand) {
        if !command.isRelease, pending.count >= timing.maximumBacklog {
            return
        }
        pending.append(command)
        guard drainTask == nil else { return }
        drainTask = Task { [weak self] in
            await self?.drain()
        }
    }

    /// Waits until every queued command, the last wake or reconnect and the Source list's request
    /// have finished (tests).
    func waitUntilIdle() async {
        await inputsTask?.value
        await activityTask?.value
        while let task = drainTask {
            await task.value
        }
    }

    private func drain() async {
        while !pending.isEmpty {
            let command = pending.removeFirst()
            do {
                try await command.send(to: sink)
                if !command.isRelease {
                    reviewPrompter?.commandSucceeded()
                }
            } catch {
                report(.fromSink(error), origin: command.toastOrigin)
            }
        }
        drainTask = nil
    }

    private func runActivity(
        _ operation: @escaping @Sendable (any RemoteCommandSink) async throws -> Void,
        then finish: @escaping @MainActor @Sendable (RemoteScreenModel) -> Void
    ) {
        let sink = self.sink
        activityTask = Task { [weak self] in
            var failure: TVError?
            do {
                try await operation(sink)
            } catch {
                failure = .fromSink(error)
            }
            guard let self else { return }
            finish(self)
            if let failure {
                report(failure)
            }
        }
    }

    /// A failed command: an error haptic (through `failureCount`) and a toast.
    private func report(_ error: TVError, origin: RemoteToast.Origin = .command) {
        guard let issue = RemoteIssue(error) else { return }
        failureCount += 1
        reviewPrompter?.commandFailed()
        if issue.dropsQueuedCommands {
            pending.removeAll { !$0.isRelease }
        }
        let next = RemoteToast(id: nextToastID, issue: issue, error: error, origin: origin)
        if let current = toast, current.message == next.message {
            toast = RemoteToast(id: current.id, issue: issue, error: error, origin: origin)
        } else {
            toast = next
            nextToastID += 1
        }
        scheduleToastTimeout()
    }

    private func scheduleToastTimeout() {
        toastTimeout?.cancel()
        toastTimeout = nil
        guard let toast, !keepsToastsVisible else { return }
        let id = toast.id
        let delay = toast.action == nil ? timing.toastDuration : timing.actionableToastDuration
        toastTimeout = scheduler.schedule(after: delay) { [weak self] in
            guard let self, self.toast?.id == id else { return }
            self.toast = nil
            self.toastTimeout = nil
        }
    }
}

// MARK: - Controls

extension RemoteScreenModel {
    private func refreshControls() {
        let newControls = Self.makeControls(
            for: device,
            reportedKeys: reportedKeys,
            reportedCapabilities: reportedCapabilities
        )
        if newControls != controls {
            controls = newControls
        }
        if isNumberPadShown, !controls.hasNumberPad {
            isNumberPadShown = false
        }
        if inputPicker != nil, sourceButton?.listsInputs != true {
            // The TV went to sleep, was lost, or no longer lists its inputs.
            closeSourceList()
        }
    }

    /// The live keys win. Until the TV reports them, the keys saved at its last connection; for a
    /// TV never connected, the keys its capabilities imply. With none, the connecting panel shows.
    /// The live capabilities win over the saved ones in the same way (they decide the Source key).
    private static func makeControls(
        for device: TVDevice,
        reportedKeys: Set<RemoteKey>,
        reportedCapabilities: Set<Capability>
    ) -> RemoteControls {
        let capabilities = reportedCapabilities.isEmpty ? device.capabilities : reportedCapabilities
        if !reportedKeys.isEmpty {
            return RemoteControls(supportedKeys: reportedKeys, capabilities: capabilities)
        }
        if !device.supportedKeys.isEmpty {
            return RemoteControls(supportedKeys: device.supportedKeys, capabilities: capabilities)
        }
        let impliedKeys = RemoteControls.impliedKeys(for: device.capabilities)
        return RemoteControls(supportedKeys: impliedKeys, capabilities: capabilities)
    }
}

/// A press, or an input switch from the Source list, waiting for the sink.
enum QueuedCommand: Hashable, Sendable {
    case tap(RemoteKey)
    case hold(RemoteKey)
    case release(RemoteKey)
    case switchInput(id: String)

    var isRelease: Bool {
        switch self {
        case .release: true
        case .tap, .hold, .switchInput: false
        }
    }

    /// What a toast about this command's failure speaks of.
    var toastOrigin: RemoteToast.Origin {
        switch self {
        case .switchInput: .inputSwitch
        case .tap, .hold, .release: .command
        }
    }

    func send(to sink: any RemoteCommandSink) async throws(TVError) {
        switch self {
        case .tap(let key): try await sink.tap(key)
        case .hold(let key): try await sink.hold(key)
        case .release(let key): try await sink.release(key)
        case .switchInput(let id): try await sink.switchInput(id: id)
        }
    }
}
