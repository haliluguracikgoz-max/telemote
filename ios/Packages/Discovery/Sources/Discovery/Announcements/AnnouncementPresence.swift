import RemoteCore

/// Tells whether a TV that does not answer is on (#28). Samsung TVs announce themselves on the
/// network every 2 s while they are on, also when nobody can reach them.
///
/// The app passes it to the session manager, which shows such a TV as unreachable instead of off.
public struct AnnouncementPresence: Sendable {
    /// Listens on this device's own network. `isMulticastEntitled`: iOS delivers announcements only
    /// to an app with the `com.apple.developer.networking.multicast` entitlement.
    public static func live(isMulticastEntitled: Bool) -> AnnouncementPresence {
        AnnouncementPresence()
    }

    /// True as soon as `device` announces itself. False when it did not within a few seconds, and at
    /// once for a kind of TV that does not announce itself. Returns promptly when the calling task is
    /// cancelled.
    public func isAnnouncing(_ device: TVDevice) async -> Bool {
        false  // The listener follows.
    }
}
