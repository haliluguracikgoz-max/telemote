import RemoteCore

/// Where the troubleshooting center was opened from, and what went wrong.
public struct TroubleshootingContext: Hashable, Sendable {
    public enum EntryPoint: Hashable, Sendable {
        /// No TV was found, or the user asked for help on the discovery screen.
        case discovery
        /// Pairing failed.
        case pairing
        /// The remote lost the TV, or a command failed.
        case remote
    }

    public var entryPoint: EntryPoint
    /// The TV's protocol, when a TV is known.
    public var tvProtocol: TVProtocol?
    /// The error that brought the user here, if any.
    public var issue: TVError?

    public init(entryPoint: EntryPoint, tvProtocol: TVProtocol? = nil, issue: TVError? = nil) {
        self.entryPoint = entryPoint
        self.tvProtocol = tvProtocol
        self.issue = issue
    }

    /// The brand whose instructions apply; nil when no TV is known yet.
    public var brand: TVBrandFamily? { tvProtocol.map(TVBrandFamily.init) }
}

/// One thing to check in the troubleshooting center (spec §8.3). Brand-specific topics carry the
/// brand whose menu names to show; nil means "brand not known yet": show every brand.
public enum TroubleshootingTopic: Hashable, Sendable {
    /// iOS local network permission for this app.
    case localNetworkPermission
    /// The phone and the TV on the same Wi-Fi network (not a guest network or another band's SSID).
    case sameNetwork
    /// The TV is on, or stays reachable in network standby (Samsung "Power On with Mobile", LG
    /// "Mobile TV On", Roku "Fast TV start", Android TV "Remote start" / "Network standby").
    case tvPower(TVBrandFamily?)
    /// Settings on the TV that allow control from phone apps (Samsung Device Connection Manager and
    /// its Access Notification, LG Connect Apps, Roku "Control by mobile apps", Android TV Remote
    /// Service).
    case tvSettings(TVBrandFamily?)
    /// Router client (AP) isolation.
    case clientIsolation
    /// A VPN on the phone.
    case vpn
    /// Where the TV shows its IP address, for manual entry.
    case findIPAddress(TVBrandFamily?)
    /// Pair the TV again (reset TV, removed from its device list, changed certificate).
    case pairAgain

    /// "Test again" applies: the app can check this topic. The others are actions.
    public var isTestable: Bool {
        switch self {
        case .localNetworkPermission, .sameNetwork, .tvPower, .tvSettings, .clientIsolation, .vpn: true
        case .findIPAddress, .pairAgain: false
        }
    }

    /// The topics for a context, the most likely fix first. Only steps that fit the TV's brand are
    /// listed; Roku Limited mode always leads with the Roku setting.
    public static func topics(for context: TroubleshootingContext) -> [TroubleshootingTopic] {
        let brand = context.brand
        let power = TroubleshootingTopic.tvPower(brand)
        let settings = TroubleshootingTopic.tvSettings(brand)
        let findIP = TroubleshootingTopic.findIPAddress(brand)
        let network: [TroubleshootingTopic] = [.sameNetwork, .localNetworkPermission, .vpn, .clientIsolation]
        let ordered: [TroubleshootingTopic]
        switch context.issue {
        case .limitedMode:
            ordered = [.tvSettings(.roku), .sameNetwork, .vpn]
        case .pairingRejected:
            ordered = [settings, .pairAgain, .sameNetwork]
        case .unauthorized, .certificateChanged, .invalidPairingCode:
            ordered = [.pairAgain, settings]
        case .pairingTimedOut where context.entryPoint == .remote:
            // A paired TV showed its own prompt and nobody answered it: most likely the TV asks every
            // time (Samsung Access Notification), which its settings fix.
            ordered = [settings, .pairAgain, .sameNetwork, power, .clientIsolation, .vpn]
        case .pairingTimedOut:
            // Samsung answers at once, without a prompt, when the phone is in another subnet.
            ordered = [.sameNetwork, .pairAgain, power, .clientIsolation, .vpn]
        case .untrustedHost:
            ordered = [.vpn, .sameNetwork, findIP]
        case .connectionRefused:
            ordered = [settings, power] + network + [findIP]
        case nil where context.entryPoint == .discovery:
            ordered = [.localNetworkPermission, .sameNetwork, power, .vpn, .clientIsolation, settings, findIP]
        case .unreachable, .timedOut, nil:
            ordered = [power] + network + [settings, findIP]
        case .pairingRequired, .unsupported, .protocolViolation, .disabledRemotely, .cancelled:
            ordered = [power] + network + [settings]
        }
        let hasTV = context.tvProtocol != nil && context.entryPoint != .discovery
        var seen: Set<TroubleshootingTopic> = []
        return ordered.filter { topic in
            if topic == .pairAgain && !hasTV {
                return false
            }
            return seen.insert(topic).inserted
        }
    }
}
