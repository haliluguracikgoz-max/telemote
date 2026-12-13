import Foundation
import ProtocolSupport
import RemoteCore
import Transport

extension LGWebOSController {
    /// Runs one command on the connected TV (docs/protocols/lg.md sections 7, 9 and 11).
    func execute(_ command: Command) async throws {
        switch command {
        case .key(let key, let action):
            // SSAP has no press-and-hold: the command engine repeats taps instead.
            guard action == .tap else { throw TVError.unsupported }
            try await press(key)
        case .text(let text):
            try await insert(text)
        case .deleteBackward(let count):
            guard (1...Command.Limits.maximumDeleteCount).contains(count) else { throw TVError.unsupported }
            try await editText(LGURI.deleteCharacters, payload: ["count": .number(Double(count))])
        case .submitText:
            try await editText(LGURI.sendEnterKey)
        case .setVolume(let level):
            guard link?.volume?.acceptsLevel == true else { throw TVError.unsupported }
            try await run(LGURI.setVolume, payload: ["volume": .number(Double(min(max(level, 0), 100)))])
        case .setMute(let muted):
            try await run(LGURI.setMute, payload: ["mute": .bool(muted)])
        case .launchApp(let id, let deepLink):
            try await launch(id, deepLink: deepLink)
        case .switchInput(let id):
            let input = try Self.identifier(id)
            try await run(LGURI.switchInput, payload: ["inputId": .string(input)])
        case .openChannel(let id):
            let channel = try Self.identifier(id)
            try await run(LGURI.openChannel, payload: ["channelId": .string(channel)])
        case .powerOn:
            try await powerOn()
        case .powerOff:
            try await powerOff()
        case .screenOff:
            try await screenOff()
        case .pointerMove(let dx, let dy):
            try await movePointer(dx: dx, dy: dy)
        case .pointerClick:
            try await sendPointer(.click)
        case .pointerScroll(let dx, let dy):
            try await scrollPointer(dx: dx, dy: dy)
        }
    }

    /// An app, input or channel id that goes back to the TV.
    static func identifier(_ raw: String) throws -> String {
        guard let id = LGText.identifier(raw) else {
            throw TVError.unsupported
        }
        return id
    }

    /// `-102` / `POWER_ERROR_0005` from `turnOnScreen`: the screen is (now) on (section 7.4).
    static func isAlreadyOn(_ error: SSAPError) -> Bool {
        guard let code = error.serviceErrorCode else { return false }
        return code == "-102" || code == "POWER_ERROR_0005"
    }

    /// A command request; the reply within `commandTimeout` says whether it worked.
    func run(_ uri: String, payload: [String: JSONValue] = [:]) async throws {
        _ = try await query(uri, payload: payload, timeout: timing.commandTimeout)
    }

    /// Sends on the pointer socket, opening it first when it closed since.
    func sendPointer(_ message: LGPointerMessage) async throws {
        if link?.pointer == nil {
            await openPointer()
        }
        guard let current = link, let pointer = current.pointer else {
            throw link?.pointerAvailable == true ? TVError.unreachable : TVError.unsupported
        }
        do {
            try await pointer.send(.text(message.text))
        } catch {
            await pointerEnded(link: current.id, generation: current.pointerGeneration)
            await pointer.close()
            throw TVError(mapping: error)
        }
    }

    private func press(_ key: RemoteKey) async throws {
        guard let current = link else { throw TVError.unreachable }
        let route = LGKeyMap.route(for: key, pointer: current.pointerAvailable, services: current.services)
        switch route {
        case .button(let name)?:
            try await sendPointer(.button(name))
        case .request(let uri)?:
            try await run(uri)
        case .toggleMute?:
            try await toggleMute(current)
        case .powerOff?:
            // `power` toggles: a TV in standby with the socket open (Quick Start+) wakes instead.
            if key == .power, current.powerState?.isTurningOff == true {
                try await powerOn()
            } else {
                try await powerOff()
            }
        case .powerOn?:
            try await powerOn()
        case nil:
            throw TVError.unsupported
        }
    }

    private func toggleMute(_ current: LGLink) async throws {
        if let muted = current.volume?.isMuted {
            try await run(LGURI.setMute, payload: ["mute": .bool(!muted)])
        } else if current.pointerAvailable {
            try await sendPointer(.button("MUTE"))
        } else {
            throw TVError.unsupported
        }
    }

    private func insert(_ text: String) async throws {
        guard !text.isEmpty else { return }
        guard text.count <= Command.Limits.maximumTextLength else { throw TVError.unsupported }
        try await editText(LGURI.insertText, payload: ["text": .string(text), "replace": 0])
    }

    /// IME requests. The first one also follows the TV's text focus: `registerRemoteKeyboard`
    /// belongs to the time a phone keyboard is in use (section 10).
    private func editText(_ uri: String, payload: [String: JSONValue] = [:]) async throws {
        if link?.observesKeyboard == false {
            link?.observesKeyboard = true
            await subscribe(.keyboard)
        }
        try await run(uri, payload: payload)
    }

    /// `system.launcher/launch`: a web address goes to the app as `params.contentTarget` (YouTube
    /// and other web apps), anything else as `contentId` (section 7.2).
    private func launch(_ appID: String, deepLink: String?) async throws {
        let id = try Self.identifier(appID)
        var payload: [String: JSONValue] = ["id": .string(id)]
        if let deepLink, !deepLink.isEmpty {
            guard deepLink.count <= Command.Limits.maximumIdentifierLength else { throw TVError.unsupported }
            let lowered = deepLink.lowercased()
            if lowered.hasPrefix("https://") || lowered.hasPrefix("http://") {
                payload["params"] = ["contentTarget": .string(deepLink)]
            } else {
                payload["contentId"] = .string(deepLink)
            }
        }
        try await run(LGURI.launch, payload: payload)
    }

    /// `system/turnOff`, not awaited: the TV may drop the socket before it answers (section 7.4).
    private func powerOff() async throws {
        guard let current = link else { throw TVError.unreachable }
        let frame = try SSAPCodec.request(id: nextRequestID(), uri: LGURI.turnOff)
        try await current.connection.send(.text(frame))
    }

    /// While connected the TV is on, in standby with the socket open (Quick Start+), or dark after
    /// `turnOffScreen`: Wake-on-LAN for standby, `turnOnScreen` for a dark screen.
    private func powerOn() async throws {
        guard let current = link else { throw TVError.unreachable }
        if current.powerState?.isTurningOff == true {
            try await wake(current)
        } else if current.screenTurnedOff {
            try await turnOnScreen(current)
        }
    }

    /// `turnOffScreen` on webOS 5 and later; webOS 4.x has the older `tv.power` service, which
    /// needs `standbyMode` (section 7.4).
    private func screenOff() async throws {
        guard let current = link else { throw TVError.unreachable }
        let release = current.hello.releaseMajor ?? 0
        guard release >= 4 else { throw TVError.unsupported }
        if !current.usesLegacyScreenService {
            do {
                try await run(LGURI.turnOffScreen)
                link?.screenTurnedOff = true
                return
            } catch TVError.unsupported where release < 5 {
                link?.usesLegacyScreenService = true
            }
        }
        try await run(LGURI.legacyTurnOffScreen, payload: ["standbyMode": "active"])
        link?.screenTurnedOff = true
    }

    private func turnOnScreen(_ current: LGLink) async throws {
        let legacy = current.usesLegacyScreenService
        let uri = legacy ? LGURI.legacyTurnOnScreen : LGURI.turnOnScreen
        let payload: [String: JSONValue] = legacy ? ["standbyMode": "active"] : [:]
        if case .failure(let error) = try await request(uri, payload: payload, timeout: timing.commandTimeout).outcome,
            !Self.isAlreadyOn(error)
        {
            throw await failure(error)
        }
        link?.screenTurnedOff = false
    }

    /// Magic packets for every known address of the TV, sent to its last address (section 11).
    private func wake(_ current: LGLink) async throws {
        var addresses = current.macAddresses
        if let known = device.macAddress, !addresses.contains(known) {
            addresses.insert(known, at: 0)
        }
        guard !addresses.isEmpty else { throw TVError.unsupported }
        let clock = dependencies.clock
        let sender = WakeOnLANSender(datagrams: dependencies.datagrams) { pause in
            try await clock.sleep(for: pause)
        }
        var sent = 0
        for address in addresses {
            sent += (try? await sender.wake(address, lastKnownIP: device.host)) ?? 0
        }
        guard sent > 0 else { throw TVError.unreachable }
    }

    private func movePointer(dx: Double, dy: Double) async throws {
        guard let step = link?.pointerRemainder.add(dx: dx, dy: dy) else { throw TVError.unreachable }
        guard step.dx != 0 || step.dy != 0 else { return }
        try await sendPointer(.move(dx: step.dx, dy: step.dy, drag: false))
    }

    private func scrollPointer(dx: Double, dy: Double) async throws {
        let stepX = Int(LGPointerRemainder.capped(dx).rounded())
        let stepY = Int(LGPointerRemainder.capped(dy).rounded())
        guard stepX != 0 || stepY != 0 else { return }
        try await sendPointer(.scroll(dx: stepX, dy: stepY))
    }
}
