import Foundation
import PairingFeature

/// One block of instructions inside a troubleshooting item.
enum TroubleshootingInstruction {
    case text(LocalizedStringResource)
    /// Numbered steps.
    case steps([LocalizedStringResource])
    /// Roku's "Control by mobile apps" setting, step by step.
    case rokuGuide
}

/// The instructions for one brand. `heading` names the brand while the TV is not known yet (the
/// center then lists every brand); nil when the instructions apply to this TV or to any TV.
struct TroubleshootingSection {
    let heading: LocalizedStringResource?
    let instructions: [TroubleshootingInstruction]

    /// Instructions that do not depend on the brand.
    static func general(_ instruction: TroubleshootingInstruction) -> [TroubleshootingSection] {
        [TroubleshootingSection(heading: nil, instructions: [instruction])]
    }

    /// One section for the TV's brand, or one per brand with a heading when it is not known.
    static func perBrand(
        _ brand: TVBrandFamily?,
        instructions: (TVBrandFamily) -> [TroubleshootingInstruction]
    ) -> [TroubleshootingSection] {
        guard let brand else {
            return TVBrandFamily.allCases.map { family in
                TroubleshootingSection(heading: family.heading, instructions: instructions(family))
            }
        }
        return [TroubleshootingSection(heading: nil, instructions: instructions(brand))]
    }
}

extension TroubleshootingTopic {
    var title: LocalizedStringResource {
        switch self {
        case .localNetworkPermission: L10n.Troubleshooting.LocalNetwork.title
        case .sameNetwork: L10n.Troubleshooting.SameNetwork.title
        case .tvPower: L10n.Troubleshooting.Power.title
        case .restartTV: L10n.Troubleshooting.RestartTv.title
        case .tvSettings: L10n.Troubleshooting.TvSettings.title
        case .clientIsolation: L10n.Troubleshooting.ClientIsolation.title
        case .vpn: L10n.Troubleshooting.Vpn.title
        case .findIPAddress: L10n.Troubleshooting.FindIp.title
        case .pairAgain: L10n.Troubleshooting.PairAgain.title
        }
    }

    /// Why the item matters, shown above its instructions.
    var summary: LocalizedStringResource {
        switch self {
        case .localNetworkPermission: L10n.Troubleshooting.LocalNetwork.body
        case .sameNetwork: L10n.Troubleshooting.SameNetwork.body
        case .tvPower: L10n.Troubleshooting.Power.body
        case .restartTV: L10n.Troubleshooting.RestartTv.body
        case .tvSettings: L10n.Troubleshooting.TvSettings.body
        case .clientIsolation: L10n.Troubleshooting.ClientIsolation.body
        case .vpn: L10n.Troubleshooting.Vpn.body
        case .findIPAddress: L10n.Troubleshooting.FindIp.body
        case .pairAgain: L10n.Troubleshooting.PairAgain.body
        }
    }

    /// What to do, per brand where the TV's menus differ.
    var sections: [TroubleshootingSection] {
        switch self {
        case .localNetworkPermission:
            TroubleshootingSection.general(.steps(Self.localNetworkSteps))
        case .sameNetwork:
            TroubleshootingSection.general(.steps(Self.sameNetworkSteps))
        case .tvPower(let brand):
            TroubleshootingSection.perBrand(brand) { [.text($0.powerInstruction)] }
        case .restartTV(let brand?):
            TroubleshootingSection.general(
                .steps([brand.restartInstruction, L10n.Troubleshooting.RestartTv.stepTest])
            )
        case .restartTV(nil):
            // What happens next comes first: nobody reads past the instructions of their own brand.
            TroubleshootingSection.general(.text(L10n.Troubleshooting.RestartTv.afterRestart))
                + TroubleshootingSection.perBrand(nil) { [.text($0.restartInstruction)] }
        case .tvSettings(let brand):
            TroubleshootingSection.perBrand(brand) { $0.settingsInstructions }
        case .clientIsolation:
            TroubleshootingSection.general(.text(L10n.Troubleshooting.ClientIsolation.step))
        case .vpn:
            TroubleshootingSection.general(.text(L10n.Troubleshooting.Vpn.step))
        case .findIPAddress(let brand):
            TroubleshootingSection.perBrand(brand) { [.text($0.findIPInstruction)] }
        case .pairAgain:
            []
        }
    }

    /// An SF Symbol for the item's header.
    var symbolName: String {
        switch self {
        case .localNetworkPermission: "network"
        case .sameNetwork: "wifi"
        case .tvPower: "power"
        case .restartTV: "arrow.clockwise"
        case .tvSettings: "gearshape"
        case .clientIsolation: "wifi.router"
        case .vpn: "network.badge.shield.half.filled"
        case .findIPAddress: "number"
        case .pairAgain: "arrow.triangle.2.circlepath"
        }
    }

    /// A stable name for UI tests.
    var identifier: String {
        switch self {
        case .localNetworkPermission: "localNetwork"
        case .sameNetwork: "sameNetwork"
        case .tvPower: "tvPower"
        case .restartTV: "restartTV"
        case .tvSettings: "tvSettings"
        case .clientIsolation: "clientIsolation"
        case .vpn: "vpn"
        case .findIPAddress: "findIP"
        case .pairAgain: "pairAgain"
        }
    }

    /// The second step is for a switch that is already on: after the app was deleted and installed
    /// again, iOS can keep blocking it until the device restarts (#28).
    private static var localNetworkSteps: [LocalizedStringResource] {
        [
            L10n.Troubleshooting.LocalNetwork.step,
            L10n.Troubleshooting.LocalNetwork.stepAlreadyOn,
        ]
    }

    private static var sameNetworkSteps: [LocalizedStringResource] {
        [
            L10n.Troubleshooting.SameNetwork.stepPhone,
            L10n.Troubleshooting.SameNetwork.stepTv,
            L10n.Troubleshooting.SameNetwork.stepBand,
        ]
    }
}

extension TVBrandFamily {
    /// The heading over this brand's instructions while the TV's brand is not known. Brand names
    /// appear only as plain text.
    var heading: LocalizedStringResource {
        switch self {
        case .samsung: L10n.Troubleshooting.Brand.samsung
        case .lg: L10n.Troubleshooting.Brand.lg
        case .roku: L10n.Troubleshooting.Brand.roku
        case .androidTV: L10n.Troubleshooting.Brand.androidTv
        case .other: L10n.Troubleshooting.Brand.other
        }
    }

    /// How to keep the TV reachable in standby, or to turn it on.
    var powerInstruction: LocalizedStringResource {
        switch self {
        case .samsung: L10n.Troubleshooting.Power.samsung
        case .lg: L10n.Troubleshooting.Power.lg
        case .roku: L10n.Troubleshooting.Power.roku
        case .androidTV: L10n.Troubleshooting.Power.androidTv
        case .other: L10n.Troubleshooting.Power.other
        }
    }

    /// How to restart the TV: the maker's own way where it names one (`docs/protocols/<brand>.md` links
    /// the pages), else the power plug. LG asks for at least one minute without power.
    var restartInstruction: LocalizedStringResource {
        switch self {
        case .samsung: L10n.Troubleshooting.RestartTv.samsung
        case .roku: L10n.Troubleshooting.RestartTv.roku
        case .androidTV: L10n.Troubleshooting.RestartTv.androidTv
        case .lg, .other: L10n.Troubleshooting.RestartTv.unplug
        }
    }

    /// The TV settings that allow control from phone apps.
    var settingsInstructions: [TroubleshootingInstruction] {
        switch self {
        case .samsung:
            [
                .text(L10n.Troubleshooting.TvSettings.samsung),
                .text(L10n.Troubleshooting.TvSettings.samsungAccessNotification),
            ]
        case .lg:
            [.text(L10n.Troubleshooting.TvSettings.lg)]
        case .roku:
            [.rokuGuide]
        case .androidTV:
            [
                .text(L10n.Troubleshooting.TvSettings.androidTvService),
                .text(L10n.Troubleshooting.TvSettings.androidTvStorage),
            ]
        case .other:
            [.text(L10n.Troubleshooting.TvSettings.other)]
        }
    }

    /// Where the TV shows its IP address.
    var findIPInstruction: LocalizedStringResource {
        switch self {
        case .samsung: L10n.Troubleshooting.FindIp.samsung
        case .lg: L10n.Troubleshooting.FindIp.lg
        case .roku: L10n.Troubleshooting.FindIp.roku
        case .androidTV: L10n.Troubleshooting.FindIp.androidTv
        case .other: L10n.Troubleshooting.FindIp.other
        }
    }
}
