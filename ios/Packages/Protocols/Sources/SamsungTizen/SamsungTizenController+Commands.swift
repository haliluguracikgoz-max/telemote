import Foundation
import ProtocolSupport
import RemoteCore
import Transport

// Commands and queries (docs/protocols/samsung.md §4.4, §4.6, §6).
extension SamsungTizenController {
    public func perform(_ command: Command) async throws {
        switch command {
        case .key(let key, let action):
            try await press(key, action)
        case .text(let text):
            try await insertText(text)
        case .deleteBackward(let characters):
            try await deleteBackward(characters)
        case .submitText:
            try await submitText()
        case .launchApp(let id, let deepLink):
            try await launchApp(id, deepLink: deepLink)
        case .openChannel(let id):
            try await openChannel(id)
        case .powerOn:
            try await powerOn()
        case .powerOff:
            try await powerOff()
        case .pointerMove(let dx, let dy):
            try await movePointer(dx: dx, dy: dy)
        case .pointerClick:
            try await clickPointer()
        case .setVolume, .setMute, .switchInput, .screenOff, .pointerScroll:
            throw TVError.unsupported
        }
    }

    /// A fresh `ed.installedApp.get`; on a timeout the last answer, if any.
    public func apps() async throws -> [TVApp] {
        let current = try connectedSession()
        let reply: SamsungEvent
        do {
            reply = try await replies.request(SamsungEvent.installedAppsEvent, timeout: SamsungTiming.appList) {
                try await self.send(SamsungMessages.installedAppsRequest(), on: current)
            }
        } catch {
            let failure = TVError(mapping: error)
            guard failure == .timedOut else { throw failure }
            guard let installedApps else { throw TVError.unsupported }
            return installedApps.map { TVApp(id: $0.id, name: $0.name) }
        }
        guard case .installedApps(let apps) = reply else { throw TVError.protocolViolation("Invalid app list") }
        return apps.map { TVApp(id: $0.id, name: $0.name) }
    }

    // MARK: Keys

    private func press(_ key: RemoteKey, _ action: KeyAction) async throws(TVError) {
        guard let code = SamsungKeys.code(for: key) else { throw .unsupported }
        let current = try connectedSession()
        switch action {
        case .tap:
            if key == .power {
                notePowerKey(current)
            }
            try await send(SamsungMessages.key(code, .click), on: current)
        case .down:
            if let held = current.heldKey, held != key, let heldCode = SamsungKeys.code(for: held) {
                mutateSession(current.generation) { $0.heldKey = nil }
                try await send(SamsungMessages.key(heldCode, .release), on: current)
            }
            mutateSession(current.generation) { $0.heldKey = key }
            startHoldTimer(for: key, generation: current.generation)
            try await send(SamsungMessages.key(code, .press), on: current)
        case .up:
            guard current.heldKey == key else { return }
            mutateSession(current.generation) { $0.heldKey = nil }
            holdTask?.cancel()
            holdTask = nil
            try await send(SamsungMessages.key(code, .release), on: current)
        }
    }

    /// KEY_POWER switches a TV off, toggles Art Mode on The Frame and wakes a set in network standby.
    /// Recorded before sending: the TV may drop the socket before the send returns.
    private func notePowerKey(_ current: SamsungSession) {
        mutateSession(current.generation) { entry in
            if entry.info.powerState == .standby {
                entry.info.powerState = .on
            } else if entry.info.isFrameTV != true {
                entry.expectsPowerOff = true
            }
        }
    }

    /// A Press without its Release ends after `SamsungTiming.maximumHold`.
    private func startHoldTimer(for key: RemoteKey, generation: Int) {
        holdTask?.cancel()
        let clock = dependencies.clock
        holdTask = Task { [weak self] in
            do {
                try await clock.sleep(for: SamsungTiming.maximumHold)
            } catch {
                return
            }
            await self?.releaseHeldKey(key, generation: generation)
        }
    }

    private func releaseHeldKey(_ key: RemoteKey, generation: Int) async {
        guard let current = session, current.generation == generation, current.heldKey == key,
            let code = SamsungKeys.code(for: key)
        else { return }
        mutateSession(generation) { $0.heldKey = nil }
        try? await send(SamsungMessages.key(code, .release), on: current)
    }

    /// Digits 300 ms apart, then Enter (docs §4.3).
    private func openChannel(_ id: String) async throws(TVError) {
        let digits = Array(id.utf8)
        guard (1...4).contains(digits.count), digits.allSatisfy({ (0x30...0x39).contains($0) }) else {
            throw .unsupported
        }
        let current = try connectedSession()
        for digit in digits {
            try await send(SamsungMessages.key("KEY_\(digit - 0x30)", .click), on: current)
            try await pause(SamsungTiming.sequenceGap)
        }
        try await send(SamsungMessages.key(SamsungKeys.enter, .click), on: current)
    }

    // MARK: Text

    /// Text goes to the field the TV reports as focused, so it needs `isTextInputFocused`.
    private func insertText(_ text: String) async throws(TVError) {
        let current = try connectedSession()
        guard current.isTextFocused else { throw .unsupported }
        let updated = current.text + text
        guard updated.count <= Command.Limits.maximumTextLength else { throw .unsupported }
        try await replaceText(with: updated, in: current)
    }

    private func deleteBackward(_ characters: Int) async throws(TVError) {
        let current = try connectedSession()
        guard current.isTextFocused else { throw .unsupported }
        guard characters > 0, !current.text.isEmpty else { return }
        try await replaceText(with: String(current.text.dropLast(characters)), in: current)
    }

    private func submitText() async throws(TVError) {
        let current = try connectedSession()
        guard current.isTextFocused else { throw .unsupported }
        try await send(SamsungMessages.inputEnd(), on: current)
    }

    /// SendInputString replaces the whole field, so the full text goes out every time.
    private func replaceText(with text: String, in current: SamsungSession) async throws(TVError) {
        let announce = !current.announcedText
        mutateSession(current.generation) {
            $0.text = text
            $0.announcedText = true
        }
        if announce {
            try await send(SamsungMessages.textReceived(), on: current)
        }
        try await send(SamsungMessages.inputString(text), on: current)
    }

    // MARK: Pointer

    /// Only while the TV accepts pointer input (`.pointer`).
    private func movePointer(dx: Double, dy: Double) async throws(TVError) {
        let current = try connectedSession()
        guard current.isTouchEnabled, let x = Self.pointerDelta(dx), let y = Self.pointerDelta(dy) else {
            throw .unsupported
        }
        guard x != 0 || y != 0 else { return }
        try await send(SamsungMessages.pointerMove(dx: x, dy: y), on: current)
    }

    private func clickPointer() async throws(TVError) {
        let current = try connectedSession()
        guard current.isTouchEnabled else { throw .unsupported }
        try await send(SamsungMessages.pointerClick(), on: current)
    }

    /// Whole TV pixels, clamped to `Command.Limits.maximumPointerDelta`.
    static func pointerDelta(_ value: Double) -> Int? {
        guard value.isFinite else { return nil }
        let limit = Command.Limits.maximumPointerDelta
        return Int(min(max(value, -limit), limit).rounded())
    }

    // MARK: Apps

    /// `ed.apps.launch` with the launch type from the app list (`DEEP_LINK` for apps not in it).
    private func launchApp(_ id: String, deepLink: String?) async throws(TVError) {
        guard (1...SamsungEvent.maximumAppIDLength).contains(id.utf16.count) else { throw .unsupported }
        if let deepLink, deepLink.utf16.count > Command.Limits.maximumIdentifierLength {
            throw .unsupported
        }
        let current = try connectedSession()
        let type = installedApps?.first(where: { $0.id == id })?.launchType ?? .deepLink
        let frame = try SamsungMessages.launch(appID: id, type: type, metaTag: deepLink ?? "")
        let reply: SamsungEvent
        do {
            reply = try await replies.request(SamsungEvent.launchEvent, timeout: SamsungTiming.launchAcknowledgement) {
                try await self.send(frame, on: current)
            }
        } catch {
            let failure = TVError(mapping: error)
            // Newer TVs never acknowledge: the launch counts as sent (docs §4.4).
            guard failure == .timedOut else { throw failure }
            return
        }
        // Any other answer (404) means the app is not installed.
        guard reply == .launchResult(true) else { throw .unsupported }
    }

    // MARK: Power

    private func powerOff() async throws(TVError) {
        let current = try connectedSession()
        guard current.info.powerState != .standby else { return }
        mutateSession(current.generation) { $0.expectsPowerOff = true }
        guard current.info.isFrameTV == true else {
            try await send(SamsungMessages.key(SamsungKeys.power, .click), on: current)
            return
        }
        // A Click only toggles Art Mode on The Frame; a long press switches it off (docs §6).
        do {
            for _ in 0..<SamsungTiming.framePowerPresses {
                try await send(SamsungMessages.key(SamsungKeys.power, .press), on: current)
                try await pause(SamsungTiming.framePowerInterval)
            }
            try await send(SamsungMessages.key(SamsungKeys.power, .release), on: current)
        } catch {
            // The Frame may switch off, dropping the socket, before the last Press went out.
            guard session?.generation == current.generation else { return }
            throw TVError(mapping: error)
        }
    }

    /// Network standby: KEY_POWER over the channel. Off or unknown: Wake-on-LAN (docs §6).
    private func powerOn() async throws(TVError) {
        if let current = session, current.isConnected {
            if current.info.powerState == .standby {
                notePowerKey(current)
                try await send(SamsungMessages.key(SamsungKeys.power, .click), on: current)
            }
            return
        }
        var info: SamsungDeviceInfo?
        do {
            info = try await fetchDeviceInfo(attempts: 1)
        } catch {
            let failure = TVError(mapping: error)
            if failure == .cancelled {
                throw failure
            }
        }
        // 2016-2019 sets have no PowerState and keep answering for a while after switching off.
        if info?.powerState == .on {
            return
        }
        if info?.powerState == .standby, await wakeFromStandby() {
            return
        }
        try await sendWakeOnLAN()
    }

    private func wakeFromStandby() async -> Bool {
        do {
            try await connect(pairing: nil, allowingStandby: true)
            let current = try connectedSession()
            notePowerKey(current)
            try await send(SamsungMessages.key(SamsungKeys.power, .click), on: current)
            return true
        } catch {
            return false
        }
    }

    /// The magic packet to the TV's address (ports 9 and 7, plus the subnet's directed broadcast
    /// when the app may send one), three rounds 100 ms apart (docs §6).
    private func sendWakeOnLAN() async throws(TVError) {
        if wakeOnLANAddress == nil {
            _ = try? await loadCredentials()
        }
        guard let address = wakeOnLANAddress else { throw .unsupported }
        let sender = WakeOnLANSender(datagrams: dependencies.datagrams, rounds: 1)
        for round in 0..<SamsungWakeOnLAN.repeatCount {
            if round > 0 {
                try await pause(SamsungWakeOnLAN.interval)
            }
            do {
                try await sender.wake(address, lastKnownIP: device.host)
            } catch {
                throw TVError(mapping: error)
            }
        }
    }
}
