import RemoteCore

/// The brand families that get their own pairing and troubleshooting instructions. The UI names a
/// brand only as plain text where the user must tell brands apart (never as a logo).
public enum TVBrandFamily: String, Hashable, Sendable, CaseIterable {
    case samsung
    case lg
    case roku
    /// Android TV and Google TV sets and streamers (Remote protocol v2).
    case androidTV
    /// Every other protocol, and the Demo TV: generic instructions.
    case other

    public init(_ tvProtocol: TVProtocol) {
        switch tvProtocol {
        case .samsungTizen: self = .samsung
        case .lgWebOS: self = .lg
        case .rokuECP: self = .roku
        case .androidTVRemote: self = .androidTV
        case .fireTV, .vizioSmartCast, .sonyBravia, .philipsJointSpace, .dlna, .demo: self = .other
        }
    }

    /// The families with dedicated instructions, in the order the UI lists them when the brand is
    /// not known yet (for example when discovery found no TV).
    public static let dedicated: [TVBrandFamily] = [.samsung, .lg, .roku, .androidTV]
}
