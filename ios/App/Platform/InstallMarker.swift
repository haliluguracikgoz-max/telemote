import Foundation

/// Tells the first launch of an installation apart from later ones.
///
/// iOS deletes the app's containers with the app but keeps its Keychain items, so a reinstalled
/// app would find the old session (and TV credentials) without the local state that belongs to
/// them, such as the cached subscription state. On the first launch the app clears what an earlier
/// installation left in the Keychain, then records the launch here.
struct InstallMarker: Hashable, Sendable {
    let fileURL: URL

    /// The marker lives in the app's data directory (`StorageLocation`), which goes with the app.
    init(directory: URL) {
        fileURL = directory.appending(path: ".installed", directoryHint: .notDirectory)
    }

    /// True once a launch of this installation was recorded.
    var hasLaunchedBefore: Bool {
        FileManager.default.fileExists(atPath: fileURL.path(percentEncoded: false))
    }

    /// Records this launch. True only for the first recorded launch of the installation. When the
    /// marker cannot be written (disk full), this answers false, so the app never clears a valid
    /// session on every launch.
    func recordLaunch() -> Bool {
        guard !hasLaunchedBefore else { return false }
        do {
            try Data().write(to: fileURL, options: [.atomic])
            return true
        } catch {
            return false
        }
    }
}
