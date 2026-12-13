import Foundation
import RemoteCore

// Lists and queries (docs/protocols/roku.md sections 5.2 to 5.9). Each one throws
// `TVError.unreachable` while the controller is not connected.
extension RokuECPController {
    /// Installed apps, read fresh from `query/apps` (inputs are in `inputs()`). `iconURL` is the
    /// app's `query/icon` address on the TV; `iconData(forApp:)` fetches and checks it.
    public func apps() async throws -> [TVApp] {
        let ticket = epoch
        do {
            try ensureConnected()
            try require(.appList)
            return try await appEntries().filter { !$0.isInput }.map { app in
                TVApp(id: app.id, name: app.name, iconURL: iconURL(forApp: app.id))
            }
        } catch {
            throw queryFailure(error, ticket: ticket)
        }
    }

    /// The inputs of a Roku TV (`tvinput.dtv`, `tvinput.hdmi1`...) in the TV's order, with the names
    /// the user gave them on the TV (the id when a name is empty). `Command.switchInput(id:)` takes
    /// the id. `query/active-app` is read alongside, so `state.currentInputID` names the input on
    /// screen even after a switch with the TV's own remote; when that answer fails or does not
    /// parse, the last known value stays.
    public func inputs() async throws -> [TVInput] {
        let ticket = epoch
        do {
            try ensureConnected()
            try require(.inputList)
            async let foregroundAnswer = fetch(ECPTarget.activeApp)
            let inputs = try await appEntries().filter(\.isInput).map { input in
                TVInput(id: input.id, name: input.name.isEmpty ? input.id : input.name)
            }
            let foreground = try optionalAnswer(await foregroundAnswer, parse: ECPParser.activeApp)
            if let foreground, ticket == epoch {
                noteForeground(foreground.appId)
            }
            return inputs
        } catch {
            throw queryFailure(error, ticket: ticket)
        }
    }

    /// The channels of the Live TV input the user did not hide. The id is the channel number
    /// (`7.1`), which `Command.openChannel(id:)` takes.
    public func channels() async throws -> [TVChannel] {
        let ticket = epoch
        do {
            try ensureConnected()
            try require(.channelList)
            let channels = try ECPParser.tvChannels(try await query(ECPTarget.tvChannels))
            return channels.filter { !$0.userHidden }.map { TVChannel(id: $0.number, number: $0.number, name: $0.name) }
        } catch {
            throw queryFailure(error, ticket: ticket)
        }
    }

    /// The icon of an app or input as image bytes (PNG, JPEG, GIF or WebP: decode by content, the
    /// `Content-Type` is not reliable). Throws `TVError.unsupported` when the TV has no icon for it.
    public func iconData(forApp id: String) async throws -> Data {
        let ticket = epoch
        do {
            try ensureConnected()
            try require(.appIcons)
            guard Self.isUsableIdentifier(id) else {
                throw TVError.unsupported
            }
            let body = try await send(.get, ECPTarget.icon(id)).body
            guard ECPImage.isImage(body) else {
                throw TVError.protocolViolation("App icon is not an image")
            }
            return body
        } catch {
            throw queryFailure(error, ticket: ticket)
        }
    }

    /// The foreground app or input (`query/active-app`); also updates `state.foregroundAppID` and
    /// `state.currentInputID`.
    public func activeApp() async throws -> RokuActiveApp {
        let ticket = epoch
        do {
            try ensureConnected()
            let activeApp = try ECPParser.activeApp(try await query(ECPTarget.activeApp))
            if ticket == epoch {
                noteForeground(activeApp.appId)
            }
            return activeApp
        } catch {
            throw queryFailure(error, ticket: ticket)
        }
    }

    /// What the foreground app is playing (`query/media-player`).
    public func mediaPlayer() async throws -> RokuMediaPlayer {
        let ticket = epoch
        do {
            try ensureConnected()
            return try ECPParser.mediaPlayer(try await query(ECPTarget.mediaPlayer))
        } catch {
            throw queryFailure(error, ticket: ticket)
        }
    }

    /// `device` updated with what the TV reported at the last connection: its name, maker and
    /// model, the MAC address of the interface in use (Wake-on-LAN), its hardware id
    /// (`uuid:roku:ecp:<serial>`, as in the SSDP `USN`) and, when connected, its capabilities.
    /// Store it back so discovery, the device list and Wake TV use the TV's own data. Nil before
    /// device-info answered.
    public func refreshedDevice() -> TVDevice? {
        guard let info = deviceInfo else {
            return nil
        }
        var updated = device
        updated.name = info.displayName
        updated.manufacturer = info.vendorName ?? updated.manufacturer
        updated.model = info.modelName ?? updated.model
        updated.macAddress = info.activeMACAddress ?? updated.macAddress
        if let serial = info.serialNumber {
            updated.hardwareIDs.insert("uuid:roku:ecp:" + serial)
        }
        if state.connection == .connected {
            updated.capabilities = state.capabilities
        }
        return updated
    }

    /// The app list including inputs.
    func appEntries() async throws -> [RokuApp] {
        try ECPParser.apps(try await query(ECPTarget.apps))
    }

    nonisolated func iconURL(forApp id: String) -> URL? {
        authority.flatMap { URL(string: "http://\($0)\(ECPTarget.icon(id))") }
    }
}
