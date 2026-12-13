import Foundation
import RemoteCore

/// What happens when the user connects to a TV, shown as a short hint under its name.
public enum PairingHint: Hashable, Sendable {
    /// Samsung and LG: the user confirms a prompt on the TV.
    case confirmOnTV
    /// Android TV and Google TV, and the PIN brands: the user types a code the TV shows.
    case codeOnTV
    /// Roku: there is no pairing step.
    case noPairing

    public init?(_ tvProtocol: TVProtocol) {
        switch tvProtocol {
        case .samsungTizen, .lgWebOS:
            self = .confirmOnTV
        case .androidTVRemote, .fireTV, .vizioSmartCast, .sonyBravia, .philipsJointSpace:
            self = .codeOnTV
        case .rokuECP:
            self = .noPairing
        case .dlna, .demo:
            return nil
        }
    }
}

/// Brand names as plain text: trademarks, never logos, written the same way in every language
/// (like the names TVs report about themselves), so they are data rather than localized copy.
public enum TVBrandName {
    /// The brand names a protocol family stands for, in display order.
    public static func names(for tvProtocol: TVProtocol) -> [String] {
        switch tvProtocol {
        case .samsungTizen:
            ["Samsung"]
        case .lgWebOS:
            ["LG"]
        case .rokuECP:
            ["Roku"]
        case .androidTVRemote:
            ["Android TV", "Google TV"]
        case .fireTV:
            ["Fire TV"]
        case .vizioSmartCast:
            ["Vizio"]
        case .sonyBravia:
            ["Sony"]
        case .philipsJointSpace:
            ["Philips"]
        case .dlna, .demo:
            []
        }
    }
}

/// One TV in the discovery list: the device plus what the row shows. Texts come from the TV
/// itself, so they are cleaned (control and bidi override characters removed, length capped)
/// before they reach the screen.
public struct DiscoveredTV: Identifiable, Hashable, Sendable {
    /// The longest name, brand or model a row shows.
    public static let maximumTextLength = 80

    public let device: TVDevice
    /// The TV's own name (or the user's name for it); never empty.
    public let name: String
    /// The maker, as plain text: the protocol's brand for Samsung and LG, otherwise what the TV
    /// reports (Roku and Android TV sets come from many makers).
    public let brand: String?
    /// The model, when the TV reports one that differs from its name.
    public let model: String?
    public let hint: PairingHint?

    public var id: DeviceID { device.id }
    public var host: String { device.host }
    public var tvProtocol: TVProtocol { device.tvProtocol }

    public init(_ device: TVDevice) {
        self.device = device
        let brand = Self.brand(for: device)
        let model = Self.cleaned(device.model)
        let name = Self.cleaned(device.displayName) ?? model ?? brand ?? device.host
        self.name = name
        self.brand = brand
        self.model = model == name ? nil : model
        hint = PairingHint(device.tvProtocol)
    }

    static func brand(for device: TVDevice) -> String? {
        let family = TVBrandName.names(for: device.tvProtocol).first
        switch device.tvProtocol {
        case .samsungTizen, .lgWebOS:
            return family
        default:
            return cleaned(device.manufacturer) ?? family
        }
    }

    /// Display text from a TV: control characters become spaces, bidi embedding, override and
    /// isolate characters are dropped (they could disguise a name), whitespace is trimmed and the
    /// length capped. Nil when nothing is left.
    static func cleaned(_ text: String?) -> String? {
        guard let text else { return nil }
        var scalars = String.UnicodeScalarView()
        for scalar in text.unicodeScalars {
            if scalar.properties.generalCategory == .control {
                scalars.append(" ")
            } else if !isBidiControl(scalar) {
                scalars.append(scalar)
            }
        }
        let trimmed = String(scalars).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        return String(trimmed.prefix(maximumTextLength))
    }

    private static func isBidiControl(_ scalar: Unicode.Scalar) -> Bool {
        (0x202A...0x202E).contains(scalar.value) || (0x2066...0x2069).contains(scalar.value)
    }
}
