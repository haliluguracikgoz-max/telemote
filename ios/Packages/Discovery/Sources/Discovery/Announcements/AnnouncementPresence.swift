import RemoteCore

/// Tells whether a TV that does not answer is on (#28). Samsung TVs announce themselves on the
/// network every 2 s while they are on, also when nobody can reach them.
///
/// The app passes it to the session manager, which shows such a TV as unreachable instead of off.
public struct AnnouncementPresence: TVPresence {
    private let interfaces: any NetworkInterfaceProviding
    private let isMulticastEntitled: Bool
    private let makeChannel: @Sendable (NetworkInterface) throws -> any DatagramChannel
    /// Long enough for two announcements, so one may get lost.
    private let listeningTime: Duration

    /// Listens on this device's own network. `isMulticastEntitled`: iOS delivers announcements only
    /// to an app with the `com.apple.developer.networking.multicast` entitlement.
    public static func live(isMulticastEntitled: Bool) -> AnnouncementPresence {
        AnnouncementPresence(
            interfaces: SystemNetworkInterfaces(),
            isMulticastEntitled: isMulticastEntitled,
            makeChannel: { try SamsungAnnouncement.channel(on: $0) }
        )
    }

    init(
        interfaces: any NetworkInterfaceProviding,
        isMulticastEntitled: Bool,
        listeningTime: Duration = .milliseconds(4_500),
        makeChannel: @escaping @Sendable (NetworkInterface) throws -> any DatagramChannel
    ) {
        self.interfaces = interfaces
        self.isMulticastEntitled = isMulticastEntitled
        self.listeningTime = listeningTime
        self.makeChannel = makeChannel
    }

    /// True as soon as `device` announces itself. False when it did not within a few seconds, and at
    /// once for a kind of TV that does not announce itself, for a TV that says it goes off, and where
    /// nothing can be heard: without the entitlement or without a local network. Returns promptly when
    /// the calling task is cancelled.
    public func isAnnouncing(_ device: TVDevice) async -> Bool {
        guard isMulticastEntitled, device.tvProtocol == .samsungTizen,
            let interface = SubnetPlanner.preferredInterface(among: interfaces.currentInterfaces()),
            let channel = try? makeChannel(interface)
        else { return false }
        defer { channel.close() }
        let isHeard: Bool? = await withDeadline(listeningTime) {
            for await datagram in channel.datagrams {
                guard let announcement = SamsungAnnouncement(datagram, on: interface),
                    device.isAnnounced(as: announcement.uuid, at: announcement.host)
                else { continue }
                return !announcement.isGoodbye
            }
            return false
        }
        return isHeard ?? false
    }
}
