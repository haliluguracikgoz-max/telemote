import Foundation

/// Where the app keeps its files (saved TVs, cached remote config). Secrets never go here: they
/// live in the Keychain.
struct StorageLocation: Hashable, Sendable {
    var directory: URL
    /// True when `directory` is inside the App Group container that widgets and intents share.
    var isShared: Bool

    /// The App Group container when this build has the App Group entitlement, else the app's own
    /// Application Support (unsigned simulator builds). UI tests get a separate directory, so they
    /// never read or wipe real data.
    static func resolve(appGroupID: String?, isUITesting: Bool) -> StorageLocation {
        var directory: URL
        var isShared = false
        if let appGroupID,
            let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroupID)
        {
            directory = container.appending(path: "Library/Application Support", directoryHint: .isDirectory)
            isShared = true
        } else {
            directory = URL.applicationSupportDirectory
        }
        directory = directory.appending(path: isUITesting ? "UITestData" : "AppData", directoryHint: .isDirectory)
        return StorageLocation(directory: directory, isShared: isShared)
    }

    /// Creates the directory when it is missing.
    func prepare() throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }

    /// Deletes the directory and everything in it (UI-test resets, account deletion).
    func removeAll() throws {
        guard FileManager.default.fileExists(atPath: directory.path(percentEncoded: false)) else { return }
        try FileManager.default.removeItem(at: directory)
    }
}
