import Foundation
import RemoteCore

/// One control session as a pure state machine (§7). The controller feeds it every decoded TV
/// message and sends the replies it returns, in order; it never touches a socket or a clock.
struct RemoteSession: Sendable {
    /// What Telemote reports about itself in `remote_configure` (§7.1, step 2).
    struct ClientInfo: Hashable, Sendable {
        var packageName: String
        var appVersion: String
    }

    let requested: RemoteFeatures
    let client: ClientInfo
    /// The bits from the TV's latest `remote_configure`; nil before the first one.
    private(set) var tvFeatures: RemoteFeatures?
    /// True from the first `remote_start`, the TV's "ready" signal (§7.1, step 5).
    private(set) var isReady = false
    /// `remote_start.started`: on, or in standby (§7.7).
    private(set) var isPoweredOn: Bool?
    private(set) var volume: VolumeState?
    private(set) var foregroundAppID: String?
    private(set) var isTextInputFocused = false
    private(set) var ime = ImeCounters()

    init(requested: RemoteFeatures = .requested, client: ClientInfo) {
        self.requested = requested
        self.client = client
    }

    /// The bits both sides support; empty until the TV's first `remote_configure`.
    var negotiated: RemoteFeatures {
        guard let tvFeatures else { return [] }
        return requested.intersection(tvFeatures)
    }

    /// Applies one message from the TV and returns the messages to send back, in order.
    mutating func receive(_ message: RemoteMessage) -> [RemoteMessage] {
        let replies = answer(message)
        applyReports(message)
        applyTextInput(message)
        return replies
    }

    /// The controller state this session shows (capability-driven UI).
    func controllerState(connection: ConnectionState) -> ControllerState {
        let features = negotiated
        let keys = features.contains(.key) ? AndroidKeyCode.supportedKeys : []
        return ControllerState(
            connection: connection,
            capabilities: features.capabilities,
            supportedKeys: keys,
            holdableKeys: keys,
            volume: volume,
            foregroundAppID: foregroundAppID,
            isTextInputFocused: isTextInputFocused
        )
    }

    /// Answers every `remote_configure`, `remote_set_active` and ping (§7.1, §7.3).
    private mutating func answer(_ message: RemoteMessage) -> [RemoteMessage] {
        var replies: [RemoteMessage] = []
        if let configure = message.configure {
            tvFeatures = RemoteFeatures(rawValue: configure.code1)
            replies.append(configureReply())
        }
        if message.setActive != nil {
            replies.append(RemoteMessage(setActive: RemoteSetActive(active: negotiated.rawValue)))
        }
        if let ping = message.pingRequest {
            replies.append(RemoteMessage(pingResponse: RemotePingResponse(val1: ping.val1)))
        }
        return replies
    }

    private func configureReply() -> RemoteMessage {
        let info = RemoteDeviceInfo(
            unknown1: 1,
            unknown2: "1",
            packageName: client.packageName,
            appVersion: client.appVersion
        )
        return RemoteMessage(configure: RemoteConfigure(code1: negotiated.rawValue, deviceInfo: info))
    }

    private mutating func applyReports(_ message: RemoteMessage) {
        if let start = message.start {
            isPoweredOn = start.started
            isReady = true
        }
        if let report = message.setVolumeLevel {
            volume = Self.volumeState(from: report)
        }
    }

    private mutating func applyTextInput(_ message: RemoteMessage) {
        if let inject = message.imeKeyInject {
            let app = inject.appInfo?.appPackage ?? ""
            if !app.isEmpty {
                foregroundAppID = app
            }
            ime.noteKeyInject(inject)
            isTextInputFocused = inject.textFieldStatus != nil
        }
        if let edit = message.imeBatchEdit {
            ime.noteBatchEdit(edit)
        }
        if let status = message.imeShowRequest?.textFieldStatus {
            ime.noteFieldCounter(status.counterField)
            isTextInputFocused = true
        }
    }

    /// The volume as 0...100. A report without `volume_max` carries no level (§7.7: Philips
    /// TPM171E, Nexus Player), so it shows nothing.
    static func volumeState(from report: RemoteSetVolumeLevel) -> VolumeState? {
        guard report.volumeMax > 0 else { return nil }
        let maximum = UInt64(report.volumeMax)
        let level = min(UInt64(report.volumeLevel), maximum)
        let percent = (level * 100 + maximum / 2) / maximum
        return VolumeState(level: Int(percent), isMuted: report.volumeMuted)
    }
}

/// The counters a text edit carries (§7.5). The key-inject values are stored every time, zeros
/// included, so a previous app's counters are never reused; when they are zero, the TV's batch-edit
/// values that arrived after them are the fallback (tronikos, issue #51).
struct ImeCounters: Hashable, Sendable {
    private var keyInjectIME: Int32 = 0
    private var keyInjectField: Int32 = 0
    private var batchIME: Int32 = 0
    private var batchField: Int32 = 0

    var imeCounter: Int32 { keyInjectIME != 0 ? keyInjectIME : batchIME }
    var fieldCounter: Int32 { keyInjectField != 0 ? keyInjectField : batchField }

    mutating func noteKeyInject(_ inject: RemoteImeKeyInject) {
        keyInjectIME = inject.appInfo?.counter ?? 0
        keyInjectField = inject.textFieldStatus?.counterField ?? 0
        batchIME = 0
        batchField = 0
    }

    mutating func noteBatchEdit(_ edit: RemoteImeBatchEdit) {
        batchIME = edit.imeCounter
        batchField = edit.fieldCounter
    }

    /// The TV confirmed an edit: the next edit uses the new field counter.
    mutating func noteFieldCounter(_ counter: Int32) {
        keyInjectField = counter
    }
}
