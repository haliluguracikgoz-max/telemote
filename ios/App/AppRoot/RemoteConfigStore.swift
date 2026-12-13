import BackendClient
import Foundation
import RemoteCore
import Synchronization

/// The last remote configuration (`GET /v1/config`), kept in a file so kill switches apply at
/// launch and offline without waiting for the network. The document holds no personal data.
///
/// The store is the app's `KillSwitchProvider`: a brand whose switch is on cannot connect, and
/// discovery hides it. The Demo TV is never switched off.
final class RemoteConfigStore: KillSwitchProvider {
    private let fileURL: URL?
    private let snapshot: Mutex<RemoteConfigSnapshot?>

    /// Reads the cached document synchronously. nil `fileURL` keeps everything in memory (UI
    /// tests and previews).
    init(fileURL: URL?) {
        self.fileURL = fileURL
        snapshot = Mutex(fileURL.flatMap(RemoteConfigStore.load))
    }

    /// The document as last received, or nil before the first answer.
    var current: RemoteConfigSnapshot? {
        snapshot.withLock { $0 }
    }

    /// The free window the sign-in screen discloses (ADR 0002): the server's, or 24 hours while no
    /// document is known (a fresh install, a first launch offline) or the server leaves it out.
    /// A server that sends 0 (no free window) hides the notice.
    var freeWindowHours: Int {
        current?.config.freeWindowHours ?? Self.defaultFreeWindowHours
    }

    /// ADR 0002's free window: 24 hours from the first sign-in.
    static let defaultFreeWindowHours = 24

    /// True when the server's minimum version is newer than `appVersion`: the app must be updated
    /// before it can be used. False before the first document and when either version does not
    /// parse, so a server-side typo never locks anyone out.
    func requiresUpdate(appVersion: String) -> Bool {
        current?.config.requiresUpdate(appVersion: appVersion) ?? false
    }

    func isDisabled(_ tvProtocol: TVProtocol) async -> Bool {
        isDisabledNow(tvProtocol)
    }

    /// `isDisabled(_:)` without suspending, for code that must decide within one frame.
    func isDisabledNow(_ tvProtocol: TVProtocol) -> Bool {
        guard tvProtocol != .demo, let config = current?.config else { return false }
        return config.isKillSwitchOn(tvProtocol.rawValue)
    }

    /// Revalidates the document with `fetch` (the backend client, which sends the cached ETag)
    /// and keeps a changed answer. Offline and server errors keep the cached document. Returns
    /// whether the server answered.
    @discardableResult
    func refresh(using fetch: @Sendable (RemoteConfigSnapshot?) async throws -> RemoteConfigSnapshot) async -> Bool {
        let previous = current
        guard let latest = try? await fetch(previous) else { return false }
        if latest != previous {
            snapshot.withLock { $0 = latest }
            save(latest)
        }
        return true
    }

    private func save(_ latest: RemoteConfigSnapshot) {
        guard let fileURL else { return }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        guard let data = try? encoder.encode(latest) else { return }
        try? data.write(to: fileURL, options: [.atomic])
    }

    private static func load(_ fileURL: URL) -> RemoteConfigSnapshot? {
        guard let data = try? Data(contentsOf: fileURL) else { return nil }
        return try? JSONDecoder().decode(RemoteConfigSnapshot.self, from: data)
    }
}
