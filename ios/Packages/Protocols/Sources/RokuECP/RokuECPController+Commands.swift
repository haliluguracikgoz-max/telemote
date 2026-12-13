import Foundation
import RemoteCore

// Commands (docs/protocols/roku.md sections 5.10, 5.11, 6 and 7). Each one checks the capability
// it needs first, so an unsupported command throws `TVError.unsupported` without a request.
extension RokuECPController {
    func execute(_ command: Command, ticket: Int) async throws {
        switch command {
        case .key(let key, let action):
            try await press(key, action)
        case .text(let text):
            try await enterText(text, ticket: ticket)
        case .deleteBackward(let count):
            try await deleteBackward(count, ticket: ticket)
        case .submitText:
            try require(.keyboard)
            try await post(ECPTarget.key("Enter", .tap))
        case .setMute(let muted):
            try await setMute(muted)
        case .launchApp(let id, let deepLink):
            try await launch(id, deepLink: deepLink)
        case .switchInput(let id):
            try await switchInput(id)
        case .openChannel(let id):
            try await openChannel(id)
        case .powerOn:
            try await setPower(on: true)
        case .powerOff:
            try await setPower(on: false)
        case .setVolume, .screenOff, .pointerMove, .pointerClick, .pointerScroll:
            // ECP has no volume level, screen-off or pointer command.
            throw TVError.unsupported
        }
    }

    func require(_ capability: Capability) throws {
        guard state.capabilities.contains(capability) else {
            throw TVError.unsupported
        }
    }

    /// `keypress` for a tap, `keydown` / `keyup` for a hold. The power key toggles: `PowerOff` when
    /// the TV is on, `PowerOn` otherwise (section 7).
    func press(_ key: RemoteKey, _ action: KeyAction) async throws {
        guard state.supportedKeys.contains(key), action == .tap || state.holdableKeys.contains(key) else {
            throw TVError.unsupported
        }
        if key == .power {
            try await togglePower()
            return
        }
        guard let name = ECPKeyMap.name(for: key) else {
            throw TVError.unsupported
        }
        trackHold(name, action)
        do {
            try await post(ECPTarget.key(name, action))
        } catch TVError.unsupported {
            // 404: this device does not know the key after all; stop offering it.
            var next = state
            next.supportedKeys.remove(key)
            next.holdableKeys.remove(key)
            state = next
            throw TVError.unsupported
        }
        await keyDidSucceed(key, action)
    }

    /// Remembers held keys before sending, so they are released even if the `keydown` failed.
    func trackHold(_ name: String, _ action: KeyAction) {
        switch action {
        case .down:
            heldKeys.insert(name)
        case .up:
            heldKeys.remove(name)
        case .tap:
            break
        }
    }

    func keyDidSucceed(_ key: RemoteKey, _ action: KeyAction) async {
        switch key {
        case .powerOn:
            isPoweredOn = true
        case .powerOff:
            isPoweredOn = false
        case .home:
            state.foregroundAppID = nil
        case .volumeUp, .volumeDown, .mute:
            if action != .down {
                await refreshVolume()
            }
        default:
            break
        }
    }

    /// Reads `power-mode` first: the TV may have been switched with its own remote since.
    func togglePower() async throws {
        var isOn = isPoweredOn
        if let body = try? await query(ECPTarget.deviceInfo), let info = try? ECPParser.deviceInfo(body) {
            isOn = info.isPoweredOn
        }
        try await setPower(on: !isOn)
    }

    func setPower(on: Bool) async throws {
        try require(on ? .powerOn : .power)
        try await post(ECPTarget.key(on ? "PowerOn" : "PowerOff", .tap))
        isPoweredOn = on
    }

    /// One `Lit_` keypress per character, in order (works while the TV shows a keyboard).
    func enterText(_ text: String, ticket: Int) async throws {
        try require(.keyboard)
        guard text.count <= Command.Limits.maximumTextLength else {
            throw TVError.unsupported
        }
        for target in ECPTarget.literals(text) {
            try ensureCurrent(ticket)
            try await post(target)
        }
    }

    func deleteBackward(_ count: Int, ticket: Int) async throws {
        try require(.keyboard)
        guard (1...Command.Limits.maximumDeleteCount).contains(count) else {
            throw TVError.unsupported
        }
        for _ in 0..<count {
            try ensureCurrent(ticket)
            try await post(ECPTarget.key("Backspace", .tap))
        }
    }

    /// Roku only toggles mute, so this needs the current state from `query/audio-device`.
    func setMute(_ muted: Bool) async throws {
        try require(.mute)
        guard let isMuted = state.volume?.isMuted else {
            throw TVError.unsupported
        }
        guard isMuted != muted else {
            return
        }
        try await post(ECPTarget.key("VolumeMute", .tap))
        state.volume?.isMuted = muted
        await refreshVolume()
    }

    /// `POST /launch/<id>`, with the deep link's parameters (see `ECPTarget.launchParameters`).
    /// An app that is not installed answers 404, thrown as `TVError.unsupported`.
    func launch(_ id: String, deepLink: String?) async throws {
        try require(.appLaunch)
        guard Self.isUsableIdentifier(id), let parameters = ECPTarget.launchParameters(deepLink: deepLink) else {
            throw TVError.unsupported
        }
        try await post(ECPTarget.launch(id, parameters: parameters))
        state.foregroundAppID = id
    }

    /// Inputs are `tvinput.*` ids from the app list, launched like apps.
    func switchInput(_ id: String) async throws {
        try require(.inputSwitch)
        guard id.hasPrefix("tvinput."), Self.isUsableIdentifier(id) else {
            throw TVError.unsupported
        }
        try await post(ECPTarget.launch(id))
        state.foregroundAppID = id
    }

    /// Tunes the Live TV input to a channel number from `channels()` (`tvinput.dtv?ch=7.1`).
    func openChannel(_ id: String) async throws {
        try require(.channelList)
        guard Self.isUsableIdentifier(id) else {
            throw TVError.unsupported
        }
        try await post(ECPTarget.launch(ECPFeatures.tunerID, parameters: [ECPParameter(name: "ch", value: id)]))
        state.foregroundAppID = ECPFeatures.tunerID
    }

    /// Reads the volume again (Roku OS 16.1+); a failure keeps the old value.
    func refreshVolume() async {
        guard hasAudioDevice, let body = try? await query(ECPTarget.audioDevice) else {
            return
        }
        guard let audio = try? ECPParser.audioDevice(body) else {
            return
        }
        state.volume = VolumeState(level: audio.volume, isMuted: audio.muted)
    }

    static func isUsableIdentifier(_ id: String) -> Bool {
        !id.isEmpty && id.count <= Command.Limits.maximumIdentifierLength
    }
}
